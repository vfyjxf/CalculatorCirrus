package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Inline expandable alternatives drawer inside a {@link PromptCardWidget}:
 * optional target-item tabs (when a machine affects multiple plan outputs),
 * scrollable alternative recipe rows with machine ownership indicator, mini
 * {@code inputs -> output} flow, rich hover tooltips, and one-click {@code Use}.
 */
public final class DecisionAlternativesDrawer {

    public static final int tabBarHeight = 20;
    public static final int rowHeight = 26;
    public static final int rowGap = 3;
    public static final int maxViewportHeight = 114;
    public static final int drawerPad = 4;

    private record TargetTabHit(Rect rect, int index, StackKey resource) {}

    private record RecipeRowHit(
        Rect rowRect,
        Rect pickButtonRect,
        @Nullable Rect machineRect,
        CompiledRecipe recipe,
        boolean owned
    ) {}

    private boolean open;
    private int selectedTargetIndex;
    private int scrollY;
    private @Nullable Rect viewportRect;
    private final List<TargetTabHit> tabHits = new ArrayList<>();
    private final List<RecipeRowHit> rowHits = new ArrayList<>();
    private final List<DecisionIcons.SlotHit> slotHits = new ArrayList<>();

    public boolean isOpen() {
        return open;
    }

    public void setOpen(boolean open) {
        this.open = open;
        if (!open) {
            scrollY = 0;
        }
    }

    public void toggle() {
        setOpen(!open);
    }

    public int selectedTargetIndex() {
        return selectedTargetIndex;
    }

    public List<StackKey> targetItems(
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        @Nullable ProductionPlan plan
    ) {
        Set<StackKey> out = new LinkedHashSet<>();
        if (prompt.recipeKey() != null && graph != null) {
            graph.recipeByKey(prompt.recipeKey()).ifPresent(rec -> {
                for (var o : rec.outputs()) {
                    out.add(o.resource());
                }
            });
        }
        if (prompt.primaryMachine() != null && plan != null && graph != null) {
            MachineEntry machine = prompt.primaryMachine();
            for (PlanStep step : plan.steps()) {
                if (step instanceof CraftStep craft && matchesMachine(craft, machine)) {
                    graph.recipeByKey(craft.recipeKey()).ifPresent(rec -> {
                        if (!rec.outputs().isEmpty()) {
                            out.add(rec.outputs().get(0).resource());
                        }
                    });
                }
            }
        }
        if (out.isEmpty() && prompt.primaryResource() != null) {
            out.add(prompt.primaryResource());
        }
        if (out.isEmpty() && prompt.raw().routeFork().isPresent()) {
            out.add(prompt.raw().routeFork().get().divergenceResource());
        }
        return List.copyOf(out);
    }

    public List<CompiledRecipe> alternatives(
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        CoPilotHost host
    ) {
        if (graph == null) {
            return List.of();
        }
        ProductionPlan plan = host.snapshot().selectedPlan().orElse(null);
        List<StackKey> targets = targetItems(prompt, graph, plan);
        if (targets.isEmpty()) {
            return List.of();
        }
        int idx = Math.max(0, Math.min(targets.size() - 1, selectedTargetIndex));
        StackKey target = targets.get(idx);
        CompiledRecipeKey excludedRecipe = prompt.recipeKey();
        MachineEntry excludedMachine = prompt.primaryMachine();

        List<CompiledRecipe> producers = new ArrayList<>();
        for (CompiledRecipe candidate : graph.producersOf(target)) {
            if (excludedRecipe != null && excludedRecipe.equals(candidate.key())) {
                continue;
            }
            if (excludedMachine != null && usesOnlyMachine(candidate, excludedMachine)) {
                continue;
            }
            producers.add(candidate);
        }
        producers.sort(
            Comparator.comparing((CompiledRecipe r) -> !DecisionIcons.isRecipeMachineOwned(r, host.snapshot()))
                    .thenComparingInt(r -> r.inputs().size())
                    .thenComparing(r -> r.key().shortString())
        );
        return List.copyOf(producers);
    }

    public int preferredHeight(ResolvedPrompt prompt, @Nullable CompiledRecipeGraph graph, CoPilotHost host) {
        if (!open) {
            return 0;
        }
        ProductionPlan plan = host.snapshot().selectedPlan().orElse(null);
        List<StackKey> targets = targetItems(prompt, graph, plan);
        List<CompiledRecipe> alts = alternatives(prompt, graph, host);
        int tabsH = targets.size() > 1 ? tabBarHeight + 3 : 0;
        int contentH = alts.isEmpty()
                ? 22
                : Math.min(maxViewportHeight, alts.size() * rowHeight + Math.max(0, alts.size() - 1) * rowGap);
        return drawerPad * 2 + tabsH + contentH + 2;
    }

    public void render(
        SceneCanvas canvas,
        int x,
        int y,
        int width,
        int height,
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        CoPilotHost host,
        int mouseX,
        int mouseY
    ) {
        render(canvas, x, y, width, height, prompt, graph, host, mouseX, mouseY, -1, -1);
    }

    public void render(
        SceneCanvas canvas,
        int x,
        int y,
        int width,
        int height,
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        CoPilotHost host,
        int mouseX,
        int mouseY,
        int pressedX,
        int pressedY
    ) {
        tabHits.clear();
        rowHits.clear();
        slotHits.clear();
        viewportRect = null;
        if (!open || width <= 0 || height <= 0) {
            return;
        }
        CirrusPalette palette = host.palette();
        canvas.fill(x, y, width, height, OreUiPaint.cardFooter(palette));
        canvas.strokeRect(x, y, width, height, palette.focusRing(), 1);

        int innerX = x + drawerPad;
        int innerW = Math.max(24, width - drawerPad * 2);
        int cursorY = y + drawerPad;

        ProductionPlan plan = host.snapshot().selectedPlan().orElse(null);
        List<StackKey> targets = targetItems(prompt, graph, plan);
        if (selectedTargetIndex >= targets.size()) {
            selectedTargetIndex = 0;
        }

        if (targets.size() > 1) {
            int tx = innerX;
            for (int i = 0; i < targets.size(); i++) {
                StackKey res = targets.get(i);
                Component name = CoPilotPaint.resourceName(res);
                int tabW = Math.min(96, 20 + canvas.font().width(name) + 6);
                if (tx + tabW > innerX + innerW && i > 0) {
                    break;
                }
                Rect tabRect = new Rect(tx, cursorY, tabW, tabBarHeight - 2);
                boolean active = i == selectedTargetIndex;
                boolean hover = tabRect.contains(mouseX, mouseY);
                boolean pressed = pressedX >= 0 && tabRect.contains(pressedX, pressedY) && hover;
                OreUiPaint.oreButton(
                    canvas,
                    tabRect.x(),
                    tabRect.y(),
                    tabRect.width(),
                    tabRect.height(),
                    palette,
                    active ? OreUiPaint.ButtonTone.accent : OreUiPaint.ButtonTone.neutral,
                    pressed,
                    hover,
                    active,
                    false
                );
                int shiftY = (pressed || active) ? 1 : 0;
                CoPilotPaint.icon(canvas, CoPilotPaint.stackOf(res, 1L), tabRect.x() + 2, tabRect.y() + 2 + shiftY, 14, palette);
                DecisionIcons.drawHorizontalMarqueeOrText(
                    canvas,
                    name,
                    tabRect.x() + 18,
                    OreUiPaint.oreButtonTextY(tabRect.y(), tabRect.height(), pressed || active, canvas),
                    Math.max(8, tabRect.width() - 21),
                    tabRect.height(),
                    active ? palette.textOnAccent() : OreUiPaint.buttonPrimaryTextColor(palette, hover && !pressed),
                    hover
                );
                tabHits.add(new TargetTabHit(tabRect, i, res));
                tx += tabW + 3;
            }
            cursorY += tabBarHeight + 2;
        }

        List<CompiledRecipe> alts = alternatives(prompt, graph, host);
        int viewH = Math.max(18, y + height - drawerPad - cursorY);
        viewportRect = new Rect(innerX, cursorY, innerW, viewH);

        if (alts.isEmpty()) {
            Component empty = CirrusLangs.Workbench.Copilot.noAlternatives.get();
            CoPilotPaint.text(
                canvas,
                empty,
                innerX + 4,
                ChromeText.centeredY(cursorY, viewH, canvas),
                palette.textMuted()
            );
            return;
        }

        int totalH = alts.size() * rowHeight + Math.max(0, alts.size() - 1) * rowGap;
        int maxScroll = Math.max(0, totalH - viewH);
        scrollY = Math.max(0, Math.min(maxScroll, scrollY));
        int scrollBarReserve = maxScroll > 0 ? 7 : 0;
        int rowW = Math.max(32, innerW - scrollBarReserve);

        int viewTop = cursorY;
        int viewBottom = cursorY + viewH;
        Component pickLabel = CirrusLangs.Workbench.Copilot.useRecipe.get();
        int pickBtnW = DecisionIcons.measureButtonWidth(canvas, pickLabel, 30, 5);

        canvas.withClip(innerX, viewTop, rowW, viewH, () -> {
            for (int i = 0; i < alts.size(); i++) {
                int ry = viewTop + i * (rowHeight + rowGap) - scrollY;
                if (ry + rowHeight < viewTop || ry > viewBottom) {
                    continue;
                }
                CompiledRecipe alt = alts.get(i);
                Rect rRect = new Rect(innerX, ry, rowW, rowHeight);
                boolean rowHover = rRect.contains(mouseX, mouseY) && mouseY >= viewTop && mouseY < viewBottom;
                boolean owned = DecisionIcons.isRecipeMachineOwned(alt, host.snapshot());

                canvas.fill(
                    rRect.x(),
                    rRect.y(),
                    rRect.width(),
                    rRect.height(),
                    rowHover ? palette.cardSurfaceHover() : palette.cardSurface()
                );
                canvas.strokeRect(
                    rRect.x(),
                    rRect.y(),
                    rRect.width(),
                    rRect.height(),
                    rowHover ? palette.focusRing() : OreUiPaint.cardDivider(palette),
                    1
                );

                int cx = rRect.x() + 3;
                int slotSize = 18;
                int slotY = rRect.y() + (rowHeight - slotSize) / 2;
                StackKey machineIcon = DecisionIcons.primaryMachineIcon(alt);
                Rect machineRect = null;
                if (machineIcon != null) {
                    machineRect = new Rect(cx, slotY, slotSize, slotSize);
                    DecisionIcons.drawSlotWithBadge(
                        canvas,
                        machineIcon,
                        1L,
                        cx,
                        slotY,
                        slotSize,
                        palette,
                        machineRect.contains(mouseX, mouseY) && rowHover,
                        owned ? palette.costS() : 0,
                        owned ? DecisionIcons.SlotBadge.owned : DecisionIcons.SlotBadge.none
                    );
                    cx += slotSize + 4;
                }

                Rect pickBtn = new Rect(rRect.right() - pickBtnW - 3, rRect.y() + 4, pickBtnW, rowHeight - 8);
                int flowW = Math.max(20, pickBtn.x() - cx - 4);
                DecisionIcons.drawMiniRecipeFlow(
                    canvas,
                    alt,
                    cx,
                    slotY,
                    flowW,
                    slotSize,
                    palette,
                    rowHover ? mouseX : -1,
                    rowHover ? mouseY : -1,
                    slotHits
                );

                boolean pickHover = pickBtn.contains(mouseX, mouseY) && rowHover;
                boolean pickPressed = pressedX >= 0 && pickBtn.contains(pressedX, pressedY) && pickHover;
                DecisionIcons.drawActionButton(
                    canvas,
                    pickBtn,
                    pickLabel,
                    owned ? DecisionIcons.ButtonTone.success : DecisionIcons.ButtonTone.neutral,
                    false,
                    pickHover,
                    pickPressed,
                    false,
                    palette
                );
                rowHits.add(new RecipeRowHit(rRect, pickBtn, machineRect, alt, owned));
            }
        });

        if (maxScroll > 0) {
            OreUiPaint.scrollbarVertical(
                canvas,
                innerX + innerW - 5,
                viewTop,
                5,
                viewH,
                scrollY,
                maxScroll,
                viewH,
                totalH,
                palette,
                1.0f
            );
        }
    }

    public boolean handleClick(
        int localX,
        int localY,
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        CoPilotHost host,
        boolean persistToWorld,
        BiConsumer<StackKey, CompiledRecipe> onPick
    ) {
        if (!open) {
            return false;
        }
        for (TargetTabHit tab : tabHits) {
            if (tab.rect.contains(localX, localY)) {
                selectedTargetIndex = tab.index;
                scrollY = 0;
                return true;
            }
        }
        if (viewportRect == null || !viewportRect.contains(localX, localY)) {
            return false;
        }
        ProductionPlan plan = host.snapshot().selectedPlan().orElse(null);
        List<StackKey> targets = targetItems(prompt, graph, plan);
        StackKey target = targets.isEmpty()
                ? null
                : targets.get(Math.max(0, Math.min(targets.size() - 1, selectedTargetIndex)));
        for (RecipeRowHit hit : rowHits) {
            if (hit.pickButtonRect.contains(localX, localY) || hit.rowRect.contains(localX, localY)) {
                StackKey outTarget = target;
                if (outTarget == null && !hit.recipe.outputs().isEmpty()) {
                    outTarget = hit.recipe.outputs().get(0).resource();
                }
                if (outTarget != null) {
                    onPick.accept(outTarget, hit.recipe);
                    host.refine(new PinResourceRecipeFeedback(outTarget, hit.recipe.key(), persistToWorld), null);
                    return true;
                }
            }
        }
        return false;
    }

    public boolean handleScroll(
        double localX,
        double localY,
        double scrollYDelta,
        ResolvedPrompt prompt,
        @Nullable CompiledRecipeGraph graph,
        CoPilotHost host
    ) {
        if (!open || viewportRect == null || !viewportRect.contains(localX, localY)) {
            return false;
        }
        List<CompiledRecipe> alts = alternatives(prompt, graph, host);
        int totalH = alts.size() * rowHeight + Math.max(0, alts.size() - 1) * rowGap;
        int maxScroll = Math.max(0, totalH - viewportRect.height());
        if (maxScroll <= 0) {
            return false;
        }
        int step = rowHeight + rowGap;
        int next = Math.max(0, Math.min(maxScroll, scrollY + (scrollYDelta > 0 ? -step : step)));
        if (next == scrollY) {
            return false;
        }
        scrollY = next;
        return true;
    }

    public @Nullable OreUiRichTooltip tooltipAt(int localX, int localY) {
        if (!open) {
            return null;
        }
        for (TargetTabHit tab : tabHits) {
            if (tab.rect.contains(localX, localY)) {
                return OreUiRichTooltip.builder(CoPilotPaint.resourceName(tab.resource))
                        .icon(tab.resource)
                        .subtitle(tab.resource.displayId())
                        .footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get())
                        .build();
            }
        }
        for (DecisionIcons.SlotHit slot : slotHits) {
            if (slot.rect().contains(localX, localY)) {
                return DecisionIcons.tooltipForSlotHit(slot);
            }
        }
        for (RecipeRowHit row : rowHits) {
            if (row.machineRect != null && row.machineRect.contains(localX, localY)) {
                StackKey icon = DecisionIcons.primaryMachineIcon(row.recipe);
                return OreUiRichTooltip.builder(CoPilotPaint.systemDisplayName(row.recipe.key().systemId()))
                        .icon(icon)
                        .badge(
                            row.owned
                                    ? CirrusLangs.Workbench.Copilot.badgeOwned.get()
                                    : CirrusLangs.Workbench.Copilot.machineLabel.get(),
                            row.owned ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.warning
                        )
                        .text(
                            row.owned
                                    ? CirrusLangs.Workbench.Copilot.tooltipOwnedMachine.get()
                                    : CirrusLangs.Workbench.Copilot.tooltipUnownedMachine.get(),
                            OreUiRichTooltip.Tone.secondary
                        )
                        .build();
            }
            if (row.rowRect.contains(localX, localY)) {
                StackKey icon = DecisionIcons.primaryMachineIcon(row.recipe);
                return OreUiRichTooltip.builder(CoPilotPaint.systemDisplayName(row.recipe.key().systemId()))
                        .icon(icon)
                        .subtitle(row.recipe.key().shortString())
                        .badge(
                            row.owned
                                    ? CirrusLangs.Workbench.Copilot.badgeOwned.get()
                                    : CirrusLangs.Workbench.Copilot.useRecipe.get(),
                            row.owned ? OreUiRichTooltip.Tone.positive : OreUiRichTooltip.Tone.accent
                        )
                        .footer(CirrusLangs.Workbench.Copilot.tooltipClickApply.get())
                        .build();
            }
        }
        return null;
    }

    private static boolean matchesMachine(CraftStep step, MachineEntry machine) {
        Optional<MachineEntry> used = step.chosenMachine();
        return used.isPresent()
                && (used.get().equals(machine)
                        || Objects.equals(used.get().canonicalKey(), machine.canonicalKey()));
    }

    private static boolean usesOnlyMachine(CompiledRecipe recipe, MachineEntry machine) {
        List<MachineEntry> accepted = recipe.machineRequirement().compatibleMachines();
        if (accepted.isEmpty()) {
            return false;
        }
        for (MachineEntry entry : accepted) {
            if (!entry.equals(machine) && !Objects.equals(entry.canonicalKey(), machine.canonicalKey())) {
                return false;
            }
        }
        return true;
    }
}
