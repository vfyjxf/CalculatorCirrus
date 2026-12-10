package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentKind;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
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
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplaySlot;
import dev.vfyjxf.cirrus.internal.integration.jei.JeiPlanBookmarkBridge;
import dev.vfyjxf.cirrus.recipe.content.DurabilityContentVisual;
import dev.vfyjxf.cirrus.recipe.content.EnergyToolContentVisual;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Canonical, unified rich OreUI tooltip builder for all non-value {@link RecipeContent} types across
 * DAG cards, Database cards, Execution Overlay, Projection previews, and Recipe slot widgets.
 *
 * <p>Design invariants:
 * <ul>
 *   <li>Renders the live {@link RecipeContent} itself (with overlays/badges) inside the tooltip header.</li>
 *   <li>Omits meaningless cardinalities ({@code +N}, {@code OR · 4 items}, {@code EXACT · 2},
 *       {@code 2 constraints}) and keeps only physically meaningful quantities (fluid mB, durability
 *       cost/uses, FE cost/capacity, output chance %).</li>
 *   <li>Uses scrollable {@link OreUiRichTooltip.Block.ItemGrid} and
 *       {@link OreUiRichTooltip.Block.ConstraintList} blocks with automatic {@code ScrollEffect}
 *       overflow detection and {@code Shift}-pin interaction (hover sub-tooltips + left-click recipes /
 *       right-click uses).</li>
 * </ul>
 */
public final class RecipeContentRichTooltips {

    public static final int defaultGridColumns = 8;
    public static final int defaultGridRows = 4;
    public static final int compactGridRows = 3;
    public static final int defaultMaxConstraintRows = 5;
    private static final int maxRecursionDepth = 2;

    public record AppendResult(
        boolean addedInteractiveGrid,
        boolean addedScrollableConstraints,
        boolean addedRuleSection,
        @Nullable Component suggestedFooter
    ) {
        public boolean hasInteractiveOrScrollable() {
            return addedInteractiveGrid || addedScrollableConstraints;
        }
    }

    private RecipeContentRichTooltips() {}

    /**
     * Builds a complete standalone {@link OreUiRichTooltip} for any non-value {@link RecipeContent}.
     * Returns {@code null} for empty content or {@link ValueContent} (callers handle ValueContent via
     * its dedicated value presentation).
     */
    public static @Nullable OreUiRichTooltip build(
        @Nullable RecipeContent content,
        @Nullable String roleBadge,
        long amountOverride,
        long nowMs,
        @Nullable Consumer<OreUiRichTooltip.Builder> extraDetails,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        if (content == null || content.isEmpty() || content instanceof ValueContent<?>) {
            return null;
        }
        long effectiveAmount = amountOverride > 0L ? amountOverride : content.amount();
        boolean isOutput = "OUTPUT".equalsIgnoreCase(roleBadge);
        PresentationSide side = isOutput ? PresentationSide.output : PresentationSide.input;
        PresentationContext iconCtx = PresentationContext.of(
            DisplaySurface.recipePreview,
            side,
            "CATALYST".equalsIgnoreCase(roleBadge),
            effectiveAmount,
            content.chance()
        );

        List<ContentStack<?, ?>> candidates = expandUniqueStacks(content);
        int visualIndex = candidates.isEmpty()
                ? 0
                : RecipeDisplaySlot.synchronizedVisualIndex(candidates.size(), nowMs);
        ContentStack<?, ?> activeStack = candidates.isEmpty()
                ? RecipeContentSlotWidget.previewStack(content, visualIndex)
                : candidates.get(visualIndex);

        Component title = resolveHeaderTitle(content, activeStack);
        @Nullable
        String subtitle = resolveHeaderSubtitle(content, activeStack);

        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title)
                .iconContent(content, iconCtx, visualIndex);
        if (activeStack != null && !activeStack.isEmpty()) {
            builder.icon(activeStack);
        }
        if (subtitle != null && !subtitle.isBlank()) {
            builder.subtitle(subtitle);
        }
        if (roleBadge != null && !roleBadge.isBlank()) {
            OreUiRichTooltip.Tone badgeTone = isOutput
                    ? OreUiRichTooltip.Tone.positive
                    : "CATALYST".equalsIgnoreCase(roleBadge)
                            ? OreUiRichTooltip.Tone.warning
                            : OreUiRichTooltip.Tone.accent;
            builder.badge(roleBadge, badgeTone);
        }

        // Only show concrete fluid amount at top level (mB is physically meaningful);
        // non-fluid single-item counts or rule cardinalities are intentionally omitted.
        if (content instanceof StackContent<?, ?> && WorkbenchFormatters.isFluid(activeStack) && effectiveAmount > 0L) {
            builder.keyValue(
                Component.translatable("cirrus.ui.workbench.flow.sub.amount"),
                Component.literal(WorkbenchFormatters.formatFluidDetailed(effectiveAmount)),
                OreUiRichTooltip.Tone.accent
            );
        }

        if (extraDetails != null) {
            extraDetails.accept(builder);
        }

        AppendResult appended = appendContentRules(
            builder,
            content,
            nowMs,
            false,
            onCandidateClick,
            0
        );

        // Independent Chance extra block (never overwrites the primary rule)
        appendChanceBlockIfPresent(builder, content.chance());

        if (appended.suggestedFooter() != null) {
            builder.text(appended.suggestedFooter(), OreUiRichTooltip.Tone.muted);
        }

        if (appended.addedInteractiveGrid()) {
            builder.pinnable(true);
            builder.footer(Component.translatable("cirrus.ui.workbench.recipe.pin_candidates_footer"));
        } else if (appended.addedScrollableConstraints()) {
            builder.pinnable(true);
            builder.footer(CirrusLangs.Content.pinScrollFooter.component());
        } else if (appended.addedRuleSection()) {
            builder.pinnable(true);
            builder.footer(CirrusLangs.Content.pinInspectFooter.component());
        }

        return builder.build();
    }

    /**
     * Appends structured OreUI blocks describing {@code content}'s matching/consumption semantics into
     * an existing tooltip builder (used by both {@link #build} and {@code DagRichTooltips}).
     */
    public static AppendResult appendContentRules(
        OreUiRichTooltip.Builder builder,
        @Nullable RecipeContent content,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        return appendContentRules(builder, content, nowMs, alreadyHasCandidateGrid, onCandidateClick, 0);
    }

    /**
     * Appends the framed probabilistic output section when {@code chance} is strictly between 0 and 1.
     */
    public static boolean appendChanceBlockIfPresent(OreUiRichTooltip.Builder builder, float chance) {
        if (chance <= 0.0f || chance >= 0.999f) {
            return false;
        }
        int pct = Math.max(1, Math.min(99, Math.round(chance * 100.0f)));
        String expected = String.format(Locale.ROOT, "%.2f", chance);
        Component readout = Component.literal(pct + "% \u00b7 ")
                .append(CirrusLangs.Content.chanceExpected.component(expected));
        builder.framedMeter(
            CirrusLangs.Content.chanceTitle.component(),
            chance,
            readout,
            OreUiRichTooltip.Tone.accent
        );
        return true;
    }

    private static AppendResult appendContentRules(
        OreUiRichTooltip.Builder builder,
        @Nullable RecipeContent content,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        if (content == null || content.isEmpty() || content instanceof ValueContent<?> || content instanceof StackContent<?, ?>) {
            return new AppendResult(false, false, false, null);
        }

        if (content instanceof TagStackContent<?> tag) {
            return appendTagRule(builder, tag, nowMs, alreadyHasCandidateGrid, onCandidateClick);
        }
        if (content instanceof TypedStackListContent<?, ?> typedList) {
            return appendStackListRule(
                builder,
                typedList.stacks(),
                null,
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick
            );
        }
        if (content instanceof StackListContent stackList) {
            Component typeHint = heterogeneousTypeHint(stackList.stacks());
            return appendStackListRule(
                builder,
                stackList.stacks(),
                typeHint,
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick
            );
        }
        if (content instanceof FluidContainerContent fluidContainer) {
            return appendFluidContainerRule(builder, fluidContainer);
        }
        if (content instanceof DurabilityContent durability) {
            return appendDurabilityRule(builder, durability, nowMs, alreadyHasCandidateGrid, onCandidateClick, depth);
        }
        if (content instanceof EnergyToolContent energyTool) {
            return appendEnergyToolRule(builder, energyTool, nowMs, alreadyHasCandidateGrid, onCandidateClick, depth);
        }
        if (content instanceof DataComponentContent<?> dataComponent) {
            return appendDataComponentRule(builder, dataComponent, nowMs, alreadyHasCandidateGrid, onCandidateClick);
        }
        if (content instanceof CompoundContent compound) {
            return appendCompoundRule(builder, compound, nowMs, alreadyHasCandidateGrid, onCandidateClick, depth);
        }
        if (content instanceof IntersectionContent intersection) {
            return appendIntersectionRule(builder, intersection, nowMs, alreadyHasCandidateGrid, onCandidateClick, depth);
        }
        if (content instanceof DifferenceComponent difference) {
            return appendDifferenceRule(builder, difference, nowMs, alreadyHasCandidateGrid, onCandidateClick);
        }
        if (content instanceof FallbackComplexContent fallback) {
            String rawName = fallback.ingredient().getClass().getSimpleName();
            return appendFallbackComplexRule(
                builder,
                fallback,
                rawName.isBlank() ? null : Component.literal(rawName),
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick
            );
        }
        if (content instanceof ComplexContent complex) {
            String rawName = complex.getClass().getSimpleName();
            return appendFallbackComplexRule(
                builder,
                complex,
                rawName.isBlank() ? null : Component.literal(rawName),
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick
            );
        }
        return new AppendResult(false, false, false, null);
    }

    private static AppendResult appendTagRule(
        OreUiRichTooltip.Builder builder,
        TagStackContent<?> tag,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        String fullTag = "#" + tag.tagKey().location();
        String shortTag = "#" + tag.tagKey().location().getPath();
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.tag,
            CirrusLangs.Content.tagTitle.component(),
            Component.literal(shortTag),
            OreUiRichTooltip.Tone.accent
        );
        List<ContentStack<?, ?>> candidates = expandUniqueStacks(tag);
        if (candidates.isEmpty()) {
            builder.text(CirrusLangs.Content.tagEmpty.component(), OreUiRichTooltip.Tone.muted);
            builder.text(Component.literal(fullTag), OreUiRichTooltip.Tone.muted);
            return new AppendResult(false, false, true, null);
        }
        builder.text(CirrusLangs.Content.tagDesc.component(), OreUiRichTooltip.Tone.secondary);
        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid) {
            addedGrid = appendCandidateGrid(
                builder,
                null,
                candidates,
                Set.of(),
                fullTag,
                nowMs,
                defaultGridColumns,
                defaultGridRows,
                onCandidateClick
            );
        }
        builder.text(Component.literal(tag.tagKey().location().toString()), OreUiRichTooltip.Tone.muted);
        return new AppendResult(addedGrid, false, true, null);
    }

    private static AppendResult appendStackListRule(
        OreUiRichTooltip.Builder builder,
        Iterable<? extends ContentStack<?, ?>> stacks,
        @Nullable Component typeHint,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        List<ContentStack<?, ?>> candidates = collectUniqueNonEmpty(stacks);
        if (candidates.size() <= 1) {
            return new AppendResult(false, false, false, null);
        }
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.multi,
            CirrusLangs.Content.alternativesTitle.component(),
            typeHint,
            OreUiRichTooltip.Tone.accent
        );
        builder.text(CirrusLangs.Content.alternativesDesc.component(), OreUiRichTooltip.Tone.secondary);
        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid) {
            addedGrid = appendCandidateGrid(
                builder,
                null,
                candidates,
                Set.of(),
                null,
                nowMs,
                defaultGridColumns,
                defaultGridRows,
                onCandidateClick
            );
        }
        return new AppendResult(addedGrid, false, true, null);
    }

    private static AppendResult appendFluidContainerRule(
        OreUiRichTooltip.Builder builder,
        FluidContainerContent fluidContainer
    ) {
        var fluids = fluidContainer.requiredFluids();
        Component primaryAmountPill = null;
        if (!fluids.isEmpty()) {
            long firstAmt = Math.max(1L, fluids.get(0).amount());
            primaryAmountPill = Component.literal(WorkbenchFormatters.formatFluidDetailed(firstAmt));
        }
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.fluid,
            CirrusLangs.Content.fluidContainer.component(),
            primaryAmountPill,
            OreUiRichTooltip.Tone.accent
        );
        builder.text(CirrusLangs.Content.fluidContainerDesc.component(), OreUiRichTooltip.Tone.secondary);

        List<OreUiRichTooltip.ConstraintRow> rows = new ArrayList<>(fluids.size());
        for (ContentStack<?, ?> required : fluids) {
            if (required == null || required.isEmpty()) {
                continue;
            }
            long amt = Math.max(1L, required.amount());
            Component name = Component.literal(displayNameOf(required));
            Component amtComp = Component.literal(WorkbenchFormatters.formatFluidDetailed(amt));
            rows.add(
                OreUiRichTooltip.ConstraintRow.condition(
                    required,
                    null,
                    null,
                    null,
                    name,
                    amtComp,
                    OreUiRichTooltip.Tone.accent,
                    false,
                    buildCandidateSubTooltip(required, false, false, null)
                )
            );
        }
        boolean scrollable = rows.size() > defaultMaxConstraintRows;
        if (!rows.isEmpty()) {
            builder.constraintList(null, rows, defaultMaxConstraintRows);
        }
        return new AppendResult(false, scrollable, true, CirrusLangs.Content.fluidContainerReturnEmpty.component());
    }

    private static AppendResult appendDurabilityRule(
        OreUiRichTooltip.Builder builder,
        DurabilityContent durability,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        boolean whole = durability.consumesWholeTool();
        OreUiRichTooltip.Tone tone = whole ? OreUiRichTooltip.Tone.danger : OreUiRichTooltip.Tone.accent;
        String compactCost = DurabilityContentVisual.formatCompactCost(durability.durabilityCost());
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.durability,
            CirrusLangs.Content.durabilityCost.component(),
            CirrusLangs.Content.costPerCraft.component(compactCost),
            tone
        );
        int maxDur = durability.maxDurability();
        String singleCostVal = maxDur > 0
                ? durability.durabilityCost() + " / " + maxDur
                : compactCost;
        builder.keyValue(
            CirrusLangs.Content.durabilitySingleCost.component(),
            Component.literal(singleCostVal),
            OreUiRichTooltip.Tone.primary
        );
        double ratio = 1.0;
        Component meterReadout;
        if (whole) {
            builder.keyValue(
                CirrusLangs.Content.durabilityFullUses.component(),
                CirrusLangs.Content.durabilityWholeTool.component(),
                OreUiRichTooltip.Tone.danger
            );
            meterReadout = CirrusLangs.Content.durabilityWholeTool.component();
        } else if (maxDur > 0) {
            long uses = Math.max(1L, durability.usesPerTool());
            Component usesComp = CirrusLangs.Content.durabilityUsesValue.component(uses);
            builder.keyValue(
                CirrusLangs.Content.durabilityFullUses.component(),
                usesComp,
                OreUiRichTooltip.Tone.accent
            );
            ratio = Math.max(0.0, Math.min(1.0, 1.0 - (double) durability.durabilityCost() / (double) maxDur));
            meterReadout = usesComp;
        } else {
            meterReadout = Component.literal(compactCost);
        }
        builder.meter(CirrusLangs.Content.durabilitySingleCost.component(), ratio, meterReadout, tone);

        boolean addedGrid = false;
        boolean addedScroll = false;
        if (depth < maxRecursionDepth && !(durability.ingredient() instanceof StackContent<?, ?>)) {
            builder.divider();
            AppendResult nested = appendContentRules(
                builder,
                durability.ingredient(),
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick,
                depth + 1
            );
            addedGrid = nested.addedInteractiveGrid();
            addedScroll = nested.addedScrollableConstraints();
        }
        Component footer = whole
                ? CirrusLangs.Content.durabilityWholeTool.component()
                : CirrusLangs.Content.durabilityReuseFooter.component();
        return new AppendResult(addedGrid, addedScroll, true, footer);
    }

    private static AppendResult appendEnergyToolRule(
        OreUiRichTooltip.Builder builder,
        EnergyToolContent energyTool,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        boolean whole = energyTool.consumesWholeTool();
        OreUiRichTooltip.Tone tone = whole ? OreUiRichTooltip.Tone.danger : OreUiRichTooltip.Tone.accent;
        String costFe = formatEnergyAmount(energyTool.energyCost()) + " FE";
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.energy,
            CirrusLangs.Content.energyToolCost.component(),
            Component.literal("-" + costFe),
            tone
        );
        builder.keyValue(
            CirrusLangs.Content.energySingleCost.component(),
            Component.literal(costFe),
            OreUiRichTooltip.Tone.primary
        );
        long maxCap = energyTool.maxCapacity();
        if (maxCap > 0L) {
            long uses = Math.max(1L, energyTool.usesPerTool());
            String capStr = EnergyToolContentVisual.formatCompactCost(maxCap);
            Component usesComp = CirrusLangs.Content.energyUsesValue.component(uses, capStr);
            builder.keyValue(
                CirrusLangs.Content.energyFullUses.component(),
                usesComp,
                OreUiRichTooltip.Tone.accent
            );
            double ratio = whole
                    ? 1.0
                    : Math.max(0.0, Math.min(1.0, 1.0 - (double) energyTool.energyCost() / (double) maxCap));
            builder.meter(CirrusLangs.Content.energySingleCost.component(), ratio, usesComp, tone);
        }

        boolean addedGrid = false;
        boolean addedScroll = false;
        if (depth < maxRecursionDepth && !(energyTool.ingredient() instanceof StackContent<?, ?>)) {
            builder.divider();
            AppendResult nested = appendContentRules(
                builder,
                energyTool.ingredient(),
                nowMs,
                alreadyHasCandidateGrid,
                onCandidateClick,
                depth + 1
            );
            addedGrid = nested.addedInteractiveGrid();
            addedScroll = nested.addedScrollableConstraints();
        }
        return new AppendResult(addedGrid, addedScroll, true, CirrusLangs.Content.energyFooter.component());
    }

    private static AppendResult appendDataComponentRule(
        OreUiRichTooltip.Builder builder,
        DataComponentContent<?> dc,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        boolean strict = dc.strict();
        VisualTexture badge = strict
                ? CirrusTextures.Icon.ContentBadge.compStrict
                : CirrusTextures.Icon.ContentBadge.compFilter;
        Component title = strict
                ? CirrusLangs.Content.dataComponentExact.component()
                : CirrusLangs.Content.dataComponentFilter.component();
        Component modePill = Component.literal(strict ? "EXACT" : "FILTER");
        OreUiRichTooltip.Tone pillTone = strict ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.secondary;

        builder.ruleHeader(badge, title, modePill, pillTone);
        builder.text(
            strict
                    ? CirrusLangs.Content.dataComponentExactDesc.component()
                    : CirrusLangs.Content.dataComponentFilterDesc.component(),
            OreUiRichTooltip.Tone.secondary
        );

        List<OreUiRichTooltip.ConstraintRow> rows = buildComponentPatchRows(dc.componentPatch(), strict);
        boolean scrollable = rows.size() > defaultMaxConstraintRows;
        if (!rows.isEmpty()) {
            builder.constraintList(null, rows, defaultMaxConstraintRows);
        }

        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid) {
            List<ContentStack<?, ?>> candidates = expandUniqueStacks(dc);
            if (candidates.size() >= 2) {
                addedGrid = appendCandidateGrid(
                    builder,
                    CirrusLangs.Content.candidatesLabel.component(),
                    candidates,
                    Set.of(),
                    null,
                    nowMs,
                    defaultGridColumns,
                    compactGridRows,
                    onCandidateClick
                );
            }
        }
        Component footer = strict
                ? CirrusLangs.Content.dataComponentExactFooter.component()
                : CirrusLangs.Content.dataComponentFilterFooter.component();
        return new AppendResult(addedGrid, scrollable, true, footer);
    }

    private static AppendResult appendCompoundRule(
        OreUiRichTooltip.Builder builder,
        CompoundContent compound,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        var children = compound.contents();
        if (children.isEmpty()) {
            return new AppendResult(false, false, false, null);
        }
        if (children.size() == 1) {
            return appendContentRules(builder, children.get(0), nowMs, alreadyHasCandidateGrid, onCandidateClick, depth);
        }
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.multi,
            CirrusLangs.Content.compoundTitle.component(),
            null,
            OreUiRichTooltip.Tone.accent
        );
        builder.text(CirrusLangs.Content.compoundDesc.component(), OreUiRichTooltip.Tone.secondary);

        List<OreUiRichTooltip.ConstraintRow> rows = new ArrayList<>(children.size());
        for (InputContent child : children) {
            rows.add(buildSubConditionRow(child, null, nowMs, onCandidateClick, depth));
        }
        boolean scrollable = rows.size() > defaultMaxConstraintRows;
        builder.constraintList(null, rows, defaultMaxConstraintRows);

        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid && depth == 0) {
            List<ContentStack<?, ?>> candidates = expandUniqueStacks(compound);
            if (candidates.size() >= 2) {
                addedGrid = appendCandidateGrid(
                    builder,
                    CirrusLangs.Content.candidatesLabel.component(),
                    candidates,
                    Set.of(),
                    null,
                    nowMs,
                    defaultGridColumns,
                    compactGridRows,
                    onCandidateClick
                );
            }
        }
        return new AppendResult(addedGrid, scrollable || hasHoverTooltips(rows), true, null);
    }

    private static AppendResult appendIntersectionRule(
        OreUiRichTooltip.Builder builder,
        IntersectionContent intersection,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        var children = intersection.contents();
        if (children.isEmpty()) {
            return new AppendResult(false, false, false, null);
        }
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.intersect,
            CirrusLangs.Content.intersectionTitle.component(),
            null,
            OreUiRichTooltip.Tone.accent
        );
        builder.text(CirrusLangs.Content.intersectionDesc.component(), OreUiRichTooltip.Tone.secondary);

        List<OreUiRichTooltip.ConstraintRow> rows = new ArrayList<>(children.size());
        for (int i = 0; i < children.size(); i++) {
            rows.add(
                buildSubConditionRow(
                    children.get(i),
                    Component.literal((i + 1) + "."),
                    nowMs,
                    onCandidateClick,
                    depth
                )
            );
        }
        boolean scrollable = rows.size() > defaultMaxConstraintRows;
        builder.constraintList(null, rows, defaultMaxConstraintRows);

        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid) {
            List<ContentStack<?, ?>> candidates = expandUniqueStacks(intersection);
            if (candidates.size() >= 2) {
                addedGrid = appendCandidateGrid(
                    builder,
                    CirrusLangs.Content.candidatesLabel.component(),
                    candidates,
                    Set.of(),
                    null,
                    nowMs,
                    defaultGridColumns,
                    compactGridRows,
                    onCandidateClick
                );
            }
        }
        return new AppendResult(addedGrid, scrollable || hasHoverTooltips(rows), true, null);
    }

    private static AppendResult appendDifferenceRule(
        OreUiRichTooltip.Builder builder,
        DifferenceComponent difference,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.exclude,
            CirrusLangs.Content.differenceTitle.component(),
            null,
            OreUiRichTooltip.Tone.danger
        );
        builder.text(
            CirrusLangs.Content.differenceBaseScope.component(describeInputSummary(difference.required())),
            OreUiRichTooltip.Tone.secondary
        );

        List<ContentStack<?, ?>> allStacks = new ArrayList<>();
        Set<Integer> excludedIndices = new LinkedHashSet<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        if (difference.required().isEnumerable()) {
            for (ContentVariant variant : difference.required().enumerate()) {
                ContentStack<?, ?> stack = toNonEmptyStack(variant);
                if (stack != null && seenKeys.add(dedupeKey(stack))) {
                    int idx = allStacks.size();
                    allStacks.add(stack);
                    if (difference.rejected().satisfy(stack)) {
                        excludedIndices.add(idx);
                    }
                }
            }
        } else if (difference.rejected().isEnumerable()) {
            for (ContentVariant variant : difference.rejected().enumerate()) {
                ContentStack<?, ?> stack = toNonEmptyStack(variant);
                if (stack != null && seenKeys.add(dedupeKey(stack))) {
                    int idx = allStacks.size();
                    allStacks.add(stack);
                    excludedIndices.add(idx);
                }
            }
        }

        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid && !allStacks.isEmpty()) {
            String baseTag = difference.required() instanceof TagStackContent<?> tag
                    ? "#" + tag.tagKey().location()
                    : null;
            addedGrid = appendCandidateGrid(
                builder,
                null,
                allStacks,
                excludedIndices,
                baseTag,
                nowMs,
                defaultGridColumns,
                defaultGridRows,
                onCandidateClick
            );
        }
        if (!excludedIndices.isEmpty()) {
            builder.text(CirrusLangs.Content.differenceExcludedHint.component(), OreUiRichTooltip.Tone.danger);
        }
        return new AppendResult(addedGrid, false, true, null);
    }

    private static AppendResult appendFallbackComplexRule(
        OreUiRichTooltip.Builder builder,
        ComplexContent content,
        @Nullable Component typePill,
        long nowMs,
        boolean alreadyHasCandidateGrid,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        builder.ruleHeader(
            CirrusTextures.Icon.ContentBadge.custom,
            CirrusLangs.Content.customRuleTitle.component(),
            typePill,
            OreUiRichTooltip.Tone.secondary
        );
        builder.text(CirrusLangs.Content.customRuleDesc.component(), OreUiRichTooltip.Tone.secondary);
        boolean addedGrid = false;
        if (!alreadyHasCandidateGrid) {
            List<ContentStack<?, ?>> candidates = expandUniqueStacks(content);
            if (candidates.size() >= 2) {
                addedGrid = appendCandidateGrid(
                    builder,
                    CirrusLangs.Content.candidatesLabel.component(),
                    candidates,
                    Set.of(),
                    null,
                    nowMs,
                    defaultGridColumns,
                    compactGridRows,
                    onCandidateClick
                );
            }
        }
        return new AppendResult(addedGrid, false, true, null);
    }

    private static OreUiRichTooltip.ConstraintRow buildSubConditionRow(
        InputContent child,
        @Nullable Component prefix,
        long nowMs,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        ContentStack<?, ?> preview = RecipeContentSlotWidget.previewStack(child, 0);
        VisualTexture badge = badgeForInput(child);
        Component summary = describeInputSummary(child);
        Component value = null;
        OreUiRichTooltip.Tone valueTone = OreUiRichTooltip.Tone.secondary;
        if (child instanceof FluidContainerContent fc && !fc.requiredFluids().isEmpty()) {
            value = Component.literal(WorkbenchFormatters.formatFluidDetailed(Math.max(1L, fc.requiredFluids().get(0).amount())));
            valueTone = OreUiRichTooltip.Tone.accent;
        } else if (child instanceof StackContent<?, ?> && WorkbenchFormatters.isFluid(preview) && child.amount() > 0L) {
            value = Component.literal(WorkbenchFormatters.formatFluidDetailed(child.amount()));
            valueTone = OreUiRichTooltip.Tone.accent;
        } else if (child instanceof DataComponentContent<?> dc) {
            value = Component.literal(dc.strict() ? "EXACT" : "FILTER");
            valueTone = dc.strict() ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.secondary;
        }
        OreUiRichTooltip subTip = depth < maxRecursionDepth
                ? buildSubConditionTooltip(child, nowMs, onCandidateClick, depth + 1)
                : null;
        boolean strict = child instanceof DataComponentContent<?> dc && dc.strict();
        return OreUiRichTooltip.ConstraintRow.condition(
            preview,
            child,
            badge,
            prefix,
            summary,
            value,
            valueTone,
            strict,
            subTip
        );
    }

    private static @Nullable OreUiRichTooltip buildSubConditionTooltip(
        InputContent child,
        long nowMs,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick,
        int depth
    ) {
        if (child.isEmpty() || child instanceof ValueContent<?>) {
            return null;
        }
        ContentStack<?, ?> preview = RecipeContentSlotWidget.previewStack(child, 0);
        OreUiRichTooltip.Builder sub = OreUiRichTooltip.builder(resolveHeaderTitle(child, preview))
                .iconContent(child, null, 0);
        if (preview != null && !preview.isEmpty()) {
            sub.icon(preview);
        }
        String subtitle = resolveHeaderSubtitle(child, preview);
        if (subtitle != null && !subtitle.isBlank()) {
            sub.subtitle(subtitle);
        }
        appendContentRules(sub, child, nowMs, false, onCandidateClick, depth);
        return sub.build();
    }

    private static boolean appendCandidateGrid(
        OreUiRichTooltip.Builder builder,
        @Nullable Component heading,
        List<ContentStack<?, ?>> candidates,
        Set<Integer> excludedIndices,
        @Nullable String tagLabel,
        long nowMs,
        int maxCols,
        int maxRows,
        @Nullable Consumer<ContentStack<?, ?>> onCandidateClick
    ) {
        if (candidates.isEmpty()) {
            return false;
        }
        List<ContentStack<?, ?>> snapshot = List.copyOf(candidates);
        Set<Integer> excludedSnap = excludedIndices.isEmpty() ? Set.of() : Set.copyOf(excludedIndices);
        int activeIdx = computeActiveNonExcludedIndex(snapshot.size(), excludedSnap, nowMs);
        OreUiRichTooltip.GridInteraction interaction = new OreUiRichTooltip.GridInteraction() {
            @Override
            public OreUiRichTooltip tooltipForItem(int index, ContentStack<?, ?> item) {
                boolean excluded = excludedSnap.contains(index);
                return buildCandidateSubTooltip(item, !excluded && index == activeIdx, excluded, tagLabel);
            }

            @Override
            public void onItemClick(int index, ContentStack<?, ?> item) {
                onItemClick(index, item, 0);
            }

            @Override
            public void onItemClick(int index, ContentStack<?, ?> item, int button) {
                if (button == 1) {
                    defaultCandidateUsesAction(item);
                } else if (onCandidateClick != null) {
                    onCandidateClick.accept(item);
                } else {
                    defaultCandidateRecipesAction(item);
                }
            }

            @Override
            public Component pinnedFooterHint(boolean scrollable) {
                return Component.translatable(
                    scrollable
                            ? "cirrus.ui.workbench.tooltip.pinned_scroll_recipe"
                            : "cirrus.ui.workbench.tooltip.pinned_recipe"
                );
            }
        };
        builder.itemGrid(heading, snapshot, maxCols, maxRows, activeIdx, excludedSnap, interaction);
        return true;
    }

    public static OreUiRichTooltip buildCandidateSubTooltip(
        ContentStack<?, ?> item,
        boolean activeInCycle,
        boolean excluded,
        @Nullable String tagLabel
    ) {
        String title = displayNameOf(item);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(title).icon(item);
        var loc = item.kind().getLocation();
        if (loc != null) {
            builder.subtitle(loc.toString());
        }
        if (excluded) {
            builder.badge(CirrusLangs.Content.differenceExcludedBadge.component(), OreUiRichTooltip.Tone.danger);
        } else if (activeInCycle) {
            builder.badge(CirrusLangs.Content.activeBadge.component(), OreUiRichTooltip.Tone.positive);
        }
        if (tagLabel != null && !tagLabel.isBlank()) {
            builder.keyValue(
                Component.translatable("cirrus.ui.content.cat_tag"),
                Component.literal(tagLabel),
                OreUiRichTooltip.Tone.accent
            );
        }
        builder.footer(Component.translatable("cirrus.ui.workbench.recipe.view_item_recipes_footer"));
        return builder.build();
    }

    public static List<ContentStack<?, ?>> expandUniqueStacks(@Nullable RecipeContent content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        if (content instanceof ToolUsageContent tool) {
            return expandUniqueStacks(tool.ingredient());
        }
        if (content instanceof StackContent<?, ?> stackContent) {
            ContentStack<?, ?> stack = stackContent.content();
            return stack == null || stack.isEmpty() ? List.of() : List.of(stack.normalize());
        }
        if (content instanceof StackListContent listContent) {
            return collectUniqueNonEmpty(listContent.stacks());
        }
        if (content instanceof TypedStackListContent<?, ?> typedList) {
            return collectUniqueNonEmpty(typedList.stacks());
        }
        if (content instanceof InputContent input && input.isEnumerable()) {
            List<ContentStack<?, ?>> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            try {
                for (ContentVariant variant : input.enumerate()) {
                    ContentStack<?, ?> stack = toNonEmptyStack(variant);
                    if (stack != null && seen.add(dedupeKey(stack))) {
                        out.add(stack);
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Headless fallback
            }
            if (!out.isEmpty()) {
                return List.copyOf(out);
            }
        }
        ContentStack<?, ?> single = RecipeContentSlotWidget.previewStack(content, 0);
        return single == null || single.isEmpty() ? List.of() : List.of(single.normalize());
    }

    private static List<ContentStack<?, ?>> collectUniqueNonEmpty(Iterable<? extends ContentStack<?, ?>> stacks) {
        List<ContentStack<?, ?>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ContentStack<?, ?> stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            ContentStack<?, ?> norm = stack.normalize();
            if (seen.add(dedupeKey(norm))) {
                out.add(norm);
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable ContentStack<?, ?> toNonEmptyStack(ContentVariant variant) {
        if (variant instanceof ContentStack<?, ?> cs && cs.notEmpty()) {
            return cs.normalize();
        }
        if (variant instanceof ContentKind<?> kind && kind.notEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport.stackFromKind(kind);
            if (stack != null && stack.notEmpty()) {
                return stack.normalize();
            }
            Object raw = kind.value();
            if (raw instanceof Item item) {
                return ContentStack.fromContent(item, 1L);
            }
            if (raw instanceof Fluid fluid) {
                return ContentStack.fromContent(fluid, 1L);
            }
        }
        return null;
    }

    private static String dedupeKey(ContentStack<?, ?> stack) {
        var loc = stack.kind().getLocation();
        String base = loc == null ? stack.toString() : loc.toString();
        if (stack.isItem()) {
            ItemStack is = stack.<Item, ItemStack>cast().value();
            DataComponentPatch patch = is.getComponentsPatch();
            if (!patch.isEmpty()) {
                return base + "|" + patch.hashCode();
            }
        }
        return base;
    }

    private static List<OreUiRichTooltip.ConstraintRow> buildComponentPatchRows(
        DataComponentPatch patch,
        boolean strict
    ) {
        if (patch.isEmpty()) {
            return List.of();
        }
        List<OreUiRichTooltip.ConstraintRow> rows = new ArrayList<>(patch.size());
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : patch.entrySet()) {
            ResourceLocation id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey());
            String keyStr = id != null ? id.getPath() : String.valueOf(entry.getKey());
            Component valueComp = entry.getValue()
                    .map(v -> Component.literal(compactComponentValue(v)))
                    .orElseGet(CirrusLangs.Content.dataComponentRemoved::component);
            rows.add(OreUiRichTooltip.ConstraintRow.keyValue(Component.literal(keyStr), valueComp, strict));
        }
        return rows;
    }

    private static String compactComponentValue(Object value) {
        String s = String.valueOf(value);
        return s.length() <= 180 ? s : (s.substring(0, 179) + "\u2026");
    }

    private static @Nullable Component heterogeneousTypeHint(Iterable<? extends ContentStack<?, ?>> stacks) {
        LinkedHashMap<Namespace, String> types = new LinkedHashMap<>();
        ContentPresentationRegistry registry = ContentPresentationRegistry.instance();
        for (ContentStack<?, ?> stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            Namespace id = stack.contentType().typeId();
            types.computeIfAbsent(id, k -> registry.derivedOrRegisteredGroup(k).displayText());
        }
        if (types.size() <= 1) {
            return null;
        }
        return Component.literal(String.join(" / ", types.values()));
    }

    private static Component resolveHeaderTitle(RecipeContent content, @Nullable ContentStack<?, ?> activeStack) {
        if (content instanceof CompoundContent && activeStack == null) {
            return CirrusLangs.Content.compoundTitle.component();
        }
        if (content instanceof IntersectionContent && activeStack == null) {
            return CirrusLangs.Content.intersectionTitle.component();
        }
        if (content instanceof FluidContainerContent fc && fc.sampleContainer().notEmpty()) {
            return Component.literal(displayNameOf(fc.sampleContainer()));
        }
        if (activeStack != null && !activeStack.isEmpty()) {
            return Component.literal(displayNameOf(activeStack));
        }
        if (content instanceof TagStackContent<?> tag) {
            return Component.literal("#" + tag.tagKey().location());
        }
        return Component.literal(ExecutionOverlayContentHelper.label(content));
    }

    private static @Nullable String resolveHeaderSubtitle(
        RecipeContent content,
        @Nullable ContentStack<?, ?> activeStack
    ) {
        if (activeStack != null && !activeStack.isEmpty()) {
            var loc = activeStack.kind().getLocation();
            if (loc != null) {
                return loc.toString();
            }
        }
        if (content instanceof TagStackContent<?> tag) {
            return tag.tagKey().location().toString();
        }
        return null;
    }

    public static String displayNameOf(ContentStack<?, ?> stack) {
        if (stack.isItem()) {
            ItemStack itemStack = stack.<Item, ItemStack>cast().value();
            if (!itemStack.isEmpty()) {
                return itemStack.getHoverName().getString();
            }
        }
        if (stack.isFluid()) {
            FluidStack fluidStack = stack.<Fluid, FluidStack>cast().value();
            if (!fluidStack.isEmpty()) {
                return fluidStack.getHoverName().getString();
            }
        }
        var loc = stack.kind().getLocation();
        return loc != null ? loc.toString() : stack.toString();
    }

    private static Component describeInputSummary(InputContent input) {
        if (input instanceof TagStackContent<?> tag) {
            return Component.literal("#" + tag.tagKey().location());
        }
        if (input instanceof StackContent<?, ?> sc && sc.content() != null && sc.content().notEmpty()) {
            return Component.literal(displayNameOf(sc.content()));
        }
        if (input instanceof StackListContent list && !list.stacks().isEmpty()) {
            return joinedStackNames(list.stacks());
        }
        if (input instanceof TypedStackListContent<?, ?> list && !list.stacks().isEmpty()) {
            return joinedStackNames(list.stacks());
        }
        if (input instanceof DataComponentContent<?> dc) {
            ContentStack<?, ?> preview = RecipeContentSlotWidget.previewStack(dc, 0);
            if (preview != null && !preview.isEmpty()) {
                return Component.literal(displayNameOf(preview));
            }
            return dc.strict()
                    ? CirrusLangs.Content.dataComponentExact.component()
                    : CirrusLangs.Content.dataComponentFilter.component();
        }
        if (input instanceof FluidContainerContent fc && !fc.requiredFluids().isEmpty()) {
            return Component.literal(displayNameOf(fc.requiredFluids().get(0)));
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
        return CirrusLangs.Content.customRuleTitle.component();
    }

    private static Component joinedStackNames(Iterable<? extends ContentStack<?, ?>> stacks) {
        List<String> names = new ArrayList<>(3);
        Set<String> seen = new LinkedHashSet<>();
        for (ContentStack<?, ?> stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            String name = displayNameOf(stack);
            if (seen.add(name)) {
                names.add(name);
                if (names.size() >= 3) {
                    break;
                }
            }
        }
        return names.isEmpty()
                ? CirrusLangs.Content.alternativesTitle.component()
                : Component.literal(String.join(" / ", names));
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

    private static int computeActiveNonExcludedIndex(int size, Set<Integer> excludedIndices, long nowMs) {
        if (size <= 0) {
            return -1;
        }
        if (excludedIndices.isEmpty()) {
            return RecipeDisplaySlot.synchronizedVisualIndex(size, nowMs);
        }
        List<Integer> valid = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            if (!excludedIndices.contains(i)) {
                valid.add(i);
            }
        }
        if (valid.isEmpty()) {
            return -1;
        }
        return valid.get(RecipeDisplaySlot.synchronizedVisualIndex(valid.size(), nowMs));
    }

    private static boolean hasHoverTooltips(List<OreUiRichTooltip.ConstraintRow> rows) {
        for (OreUiRichTooltip.ConstraintRow row : rows) {
            if (row.hoverTooltip() != null && !row.hoverTooltip().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static String formatEnergyAmount(long energy) {
        if (energy >= 1_000_000L) {
            return EnergyToolContentVisual.formatCompactCost(energy);
        }
        return String.format(Locale.ROOT, "%,d", energy);
    }

    private static void defaultCandidateRecipesAction(ContentStack<?, ?> item) {
        if (item == null || item.isEmpty()) {
            return;
        }
        try {
            JeiPlanBookmarkBridge.showRecipesFor(StackKey.of(item));
        } catch (RuntimeException | LinkageError ignored) {
            // Headless / no-JEI fallback
        }
    }

    private static void defaultCandidateUsesAction(ContentStack<?, ?> item) {
        if (item == null || item.isEmpty()) {
            return;
        }
        try {
            JeiPlanBookmarkBridge.showUsesFor(StackKey.of(item));
        } catch (RuntimeException | LinkageError ignored) {
            // Headless / no-JEI fallback
        }
    }
}
