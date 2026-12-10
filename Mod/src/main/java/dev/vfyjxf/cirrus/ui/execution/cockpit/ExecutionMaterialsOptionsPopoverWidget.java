package dev.vfyjxf.cirrus.ui.execution.cockpit;

import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.MainPanel;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.insetTop;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.positionAbsolute;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

/**
 * Compact 2-row floating OreUI popover anchored to the Materials header options trigger button.
 * Provides icon-only Filter and Sort controls with descriptive tooltips without shifting panel layout.
 */
public final class ExecutionMaterialsOptionsPopoverWidget extends Widget implements OreUiTooltipProvider {

    private static final int popoverW = 152;
    private static final int popoverH = 52;
    private static final int pad = 6;
    private static final int btnH = 18;
    private static final int gap = 3;

    private static final ExecutionMaterialsPanelWidget.SortMode[] sortModes = {
            ExecutionMaterialsPanelWidget.SortMode.shortfall,
            ExecutionMaterialsPanelWidget.SortMode.required,
            ExecutionMaterialsPanelWidget.SortMode.progress,
            ExecutionMaterialsPanelWidget.SortMode.name
    };

    private final MainPanel cockpit;
    private boolean open;
    private int lastX = Integer.MIN_VALUE;
    private int lastY = Integer.MIN_VALUE;
    private int lastW = Integer.MIN_VALUE;

    private final Rect[] filterRects = new Rect[3];
    private final Rect[] sortRects = new Rect[sortModes.length];
    private @Nullable Rect orderRect;

    public ExecutionMaterialsOptionsPopoverWidget(MainPanel cockpit) {
        this.cockpit = cockpit;
        setInteractive(true);
        setFocusable(true);
        setVisible(false);
        useStyle(UIStyle.of(positionAbsolute(), insetLeft(4), insetTop(4), widthOf(popoverW), heightOf(popoverH)));

        onMouseClicked((input, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            ctx.consume();
            return EventDispatch.consumed;
        });

        onMouseClick((input, clickCount, ctx) -> {
            if (!open) {
                return EventDispatch.pass;
            }
            if (!input.isLeftClick()) {
                ctx.consume();
                return EventDispatch.consumed;
            }
            FloatPos local = input.mouseRelative(this);
            int lx = (int) Math.round(local.x());
            int ly = (int) Math.round(local.y());
            ExecutionMaterialsPanelWidget mat = cockpit.materialsPanel();

            ExecutionMaterialsPanelWidget.FilterMode[] filters = ExecutionMaterialsPanelWidget.FilterMode.values();
            for (int i = 0; i < filterRects.length; i++) {
                if (filterRects[i] != null && filterRects[i].contains(lx, ly)) {
                    mat.setFilterMode(filters[i]);
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
            }
            for (int i = 0; i < sortRects.length; i++) {
                if (sortRects[i] != null && sortRects[i].contains(lx, ly)) {
                    ExecutionMaterialsPanelWidget.SortMode clicked = sortModes[i];
                    if (mat.sortMode() == clicked) {
                        mat.setAscending(!mat.ascending());
                    } else {
                        mat.setSortMode(clicked);
                    }
                    CirrusUiSound.playClickSound();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
            }
            if (orderRect != null && orderRect.contains(lx, ly)) {
                mat.setAscending(!mat.ascending());
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            }

            ctx.consume();
            return EventDispatch.consumed;
        });

        onKeyPressed((input, ctx) -> {
            if (open && input.key().getValue() == GLFW.GLFW_KEY_ESCAPE) {
                setOpen(false);
                ctx.consume();
                return EventDispatch.consumed;
            }
            return EventDispatch.pass;
        });
    }

    public boolean isOpen() {
        return open;
    }

    public void setOpen(boolean open) {
        this.open = open;
        setVisible(open);
        if (open) {
            syncPosition();
        }
    }

    public void toggle() {
        setOpen(!open);
    }

    public void syncPosition() {
        if (!open) {
            return;
        }
        int panelW = cockpit.width();
        int panelH = cockpit.height();
        if (panelW <= 0 || panelH <= 0) {
            return;
        }
        int w = Math.min(popoverW, Math.max(120, panelW - 14));
        Rect anchor = cockpit.materialsPanel().optionsAnchorInPanel(cockpit);
        int x;
        int y;
        if (anchor != null) {
            x = anchor.right() - w;
            y = anchor.bottom() + 3;
            int bottomLimit = panelH - ExecutionDiagnosticsDrawerWidget.collapsedHeight - 4;
            if (y + popoverH > bottomLimit) {
                y = Math.max(cockpit.topFixedHeight() + 2, anchor.y() - popoverH - 3);
            }
        } else {
            x = panelW - w - 10;
            y = cockpit.topFixedHeight() + 28;
        }
        x = Math.max(4, Math.min(panelW - w - 4, x));
        y = Math.max(4, Math.min(panelH - popoverH - 4, y));

        if (x != lastX || y != lastY || w != lastW) {
            lastX = x;
            lastY = y;
            lastW = w;
            useStyle(UIStyle.of(positionAbsolute(), insetLeft(x), insetTop(y), widthOf(w), heightOf(popoverH)));
        }
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        if (!open) {
            return null;
        }
        ExecutionMaterialsPanelWidget mat = cockpit.materialsPanel();
        ExecutionMaterialsPanelWidget.FilterMode[] filters = ExecutionMaterialsPanelWidget.FilterMode.values();
        for (int i = 0; i < filterRects.length; i++) {
            if (filterRects[i] != null && filterRects[i].contains(localX, localY)) {
                ExecutionMaterialsPanelWidget.FilterMode fm = filters[i];
                return OreUiRichTooltip.builder(ExecutionMaterialsPanelWidget.filterLabel(fm))
                        .badge(
                            mat.filterMode() == fm ? "ACTIVE" : "FILTER",
                            fm == ExecutionMaterialsPanelWidget.FilterMode.missing
                                    ? OreUiRichTooltip.Tone.warning
                                    : (fm == ExecutionMaterialsPanelWidget.FilterMode.ready
                                            ? OreUiRichTooltip.Tone.positive
                                            : OreUiRichTooltip.Tone.accent)
                        ).text(CirrusLangs.Execution.Cockpit.matTipFilterDesc.get(), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
        }
        for (int i = 0; i < sortRects.length; i++) {
            if (sortRects[i] != null && sortRects[i].contains(localX, localY)) {
                ExecutionMaterialsPanelWidget.SortMode sm = sortModes[i];
                return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.matSortTip.get())
                        .badge(
                            ExecutionMaterialsPanelWidget.sortLabel(sm),
                            mat.sortMode() == sm ? OreUiRichTooltip.Tone.accent : OreUiRichTooltip.Tone.secondary
                        ).text(CirrusLangs.Execution.Cockpit.matSortTipDesc.get(), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
        }
        if (orderRect != null && orderRect.contains(localX, localY)) {
            return OreUiRichTooltip.builder(CirrusLangs.Execution.Cockpit.matOrderTip.get())
                    .badge(mat.ascending() ? "ASC" : "DESC", OreUiRichTooltip.Tone.secondary).build();
        }
        return null;
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        if (!open) {
            return;
        }
        syncPosition();
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        WorkbenchThemeMode mode = ExecutionCockpitTheme.mode(this);
        CirrusPalette p = ExecutionCockpitTheme.palette(this);
        ExecutionMaterialsPanelWidget mat = cockpit.materialsPanel();

        // Crisp floating OreUI popover frame with soft drop shadow
        int shadow = OreUiPaint.outerInk(p);
        canvas.fill(2, 3, w, h, OreUiPaint.withAlpha(shadow, 0.24f));
        canvas.fill(1, 2, w, h, OreUiPaint.withAlpha(shadow, 0.34f));
        canvas.texture(CirrusTextures.Workbench.dockIsland(mode), 0, 0, w, h);
        canvas.strokeRect(0, 0, w, h, shadow, 1);

        int innerX = pad;
        int innerW = Math.max(40, w - pad * 2);

        // Row 1: Pure icon-only Filter buttons [All] [Missing] [Ready]
        int row1Y = pad;
        ExecutionMaterialsPanelWidget.FilterMode[] filters = ExecutionMaterialsPanelWidget.FilterMode.values();
        int fW = Math.max(18, (innerW - gap * 2) / 3);
        for (int i = 0; i < filters.length; i++) {
            int fx = innerX + i * (fW + gap);
            int fw = i == filters.length - 1 ? Math.max(18, innerX + innerW - fx) : fW;
            Rect r = new Rect(fx, row1Y, fw, btnH);
            filterRects[i] = r;
            boolean sel = mat.filterMode() == filters[i];
            if (filters[i] == ExecutionMaterialsPanelWidget.FilterMode.all) {
                ExecutionCockpitTheme.drawIconButton(
                    canvas,
                    r,
                    mode,
                    p,
                    CirrusTextures.Icon.databaseUnselect,
                    12,
                    12,
                    sel,
                    false,
                    true,
                    mouseX,
                    mouseY
                );
            } else if (filters[i] == ExecutionMaterialsPanelWidget.FilterMode.missing) {
                boolean hov = r.contains(mouseX, mouseY);
                if (sel) {
                    OreUiPaint.selectedToggle(canvas, r.x(), r.y(), r.width(), r.height(), p, hov);
                } else {
                    OreUiPaint.raisedButton(canvas, r.x(), r.y(), r.width(), r.height(), p, false, hov, false, false);
                }
                int cx = r.x() + r.width() / 2;
                int cy = r.y() + (r.height() - (sel ? 0 : 2)) / 2;
                int ink = sel
                        ? p.ruleHardBan()
                        : OreUiPaint.isInvertedHover(p, hov) ? p.textOnAccent() : (hov ? p.ruleHardBan() : p.textSecondary());
                canvas.strokeRect(cx - 4, cy - 4, 9, 9, ink, 1);
                canvas.fill(cx, cy - 2, 1, 3, ink);
                canvas.fill(cx, cy + 2, 1, 1, ink);
            } else {
                ExecutionCockpitTheme.drawIconButton(
                    canvas,
                    r,
                    mode,
                    p,
                    CirrusTextures.Icon.finished,
                    12,
                    12,
                    sel,
                    false,
                    true,
                    mouseX,
                    mouseY
                );
            }
        }

        // Row 2: Pure icon-only Sort buttons + Asc/Desc
        int row2Y = row1Y + btnH + 4;
        int ordW = 20;
        orderRect = new Rect(innerX + innerW - ordW, row2Y, ordW, btnH);
        ExecutionCockpitTheme.drawIconButton(
            canvas,
            orderRect,
            mode,
            p,
            mat.ascending() ? CirrusTextures.Icon.sortAscending : CirrusTextures.Icon.sortDescending,
            11,
            11,
            false,
            false,
            true,
            mouseX,
            mouseY
        );

        int sortSpan = Math.max(24, orderRect.x() - gap - innerX);
        int sCount = sortModes.length;
        int sW = Math.max(16, (sortSpan - gap * (sCount - 1)) / sCount);
        for (int i = 0; i < sCount; i++) {
            int sx = innerX + i * (sW + gap);
            int sw = i == sCount - 1 ? Math.max(16, innerX + sortSpan - sx) : sW;
            Rect r = new Rect(sx, row2Y, sw, btnH);
            sortRects[i] = r;
            boolean sel = mat.sortMode() == sortModes[i];
            ExecutionCockpitTheme.drawIconButton(
                canvas,
                r,
                mode,
                p,
                sortIcon(sortModes[i], sel),
                12,
                12,
                sel,
                false,
                true,
                mouseX,
                mouseY
            );
        }
    }

    private static ImageTexture sortIcon(ExecutionMaterialsPanelWidget.SortMode mode, boolean active) {
        return switch (mode) {
            case shortfall -> active
                    ? CirrusTextures.Icon.Calc.Sort.missingFirstPressed
                    : CirrusTextures.Icon.Calc.Sort.missingFirst;
            case required -> active
                    ? CirrusTextures.Icon.Calc.Sort.numberPressed
                    : CirrusTextures.Icon.Calc.Sort.number;
            case progress -> active
                    ? CirrusTextures.Icon.Calc.Sort.availableFirstPressed
                    : CirrusTextures.Icon.Calc.Sort.availableFirst;
            case name, stage -> active
                    ? CirrusTextures.Icon.Calc.Sort.namePressed
                    : CirrusTextures.Icon.Calc.Sort.name;
        };
    }
}
