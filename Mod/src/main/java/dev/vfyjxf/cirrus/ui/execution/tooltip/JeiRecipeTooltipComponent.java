package dev.vfyjxf.cirrus.ui.execution.tooltip;

import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.internal.integration.jei.CirrusJeiPlugin;
import dev.vfyjxf.cirrus.recipe.system.VanillaBrewingRecipe;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiCategoryRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.jei.JeiRecipeLayoutResolver;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.drawable.IScalableDrawable;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.vanilla.IJeiBrewingRecipe;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

public record JeiRecipeTooltipComponent(
    IRecipeLayoutDrawable<?> layout,
    int width,
    int height,
    int borderOffsetX,
    int borderOffsetY,
    int leftPadding
) implements TooltipComponent {
    private static final int layoutCacheMaxSize = 128;
    private static final int recipePreviewBorderSize = 4;
    private static final Map<LayoutCacheKey, IRecipeLayoutDrawable<?>> layoutCache = new LinkedHashMap<>(
        16,
        0.75f,
        true
    ) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<LayoutCacheKey, IRecipeLayoutDrawable<?>> eldest) {
            return size() > layoutCacheMaxSize;
        }
    };
    private static final Map<IRecipeLayoutDrawable<?>, Long> layoutTickCache = new WeakHashMap<>();
    private static final IScalableDrawable recipePreviewBackground = new CirrusRecipePreviewBackground();

    public static @Nullable JeiRecipeTooltipComponent create(@Nullable RecipeEntry<?> recipe) {
        return create(recipe, 0);
    }

    public static @Nullable JeiRecipeTooltipComponent create(@Nullable RecipeEntry<?> recipe, int leftPadding) {
        IRecipeLayoutDrawable<?> layout = createLayoutDrawable(recipe);
        if (layout == null) {
            return null;
        }
        layout.setPosition(0, 0);
        Rect2i rect = layout.getRectWithBorder();
        return new JeiRecipeTooltipComponent(
            layout,
            Math.max(1, rect.getWidth()),
            Math.max(1, rect.getHeight()),
            rect.getX(),
            rect.getY(),
            Math.max(0, leftPadding)
        );
    }

    public static ClientTooltipComponent toClient(JeiRecipeTooltipComponent data) {
        return new Client(data);
    }

    public static void clearLayoutCache() {
        synchronized (layoutCache) {
            layoutCache.clear();
        }
        synchronized (layoutTickCache) {
            layoutTickCache.clear();
        }
    }

    public static @Nullable IRecipeLayoutDrawable<?> createLayoutDrawable(@Nullable RecipeEntry<?> entry) {
        return createLayoutDrawable(entry, true);
    }

    public static @Nullable IRecipeLayoutDrawable<?> createIndependentLayoutDrawable(@Nullable RecipeEntry<?> entry) {
        return createLayoutDrawable(entry, false);
    }

    private static @Nullable IRecipeLayoutDrawable<?> createLayoutDrawable(
        @Nullable RecipeEntry<?> entry,
        boolean cache
    ) {
        if (entry == null) {
            return null;
        }
        try {
            LayoutContext context = layoutContextOrNull();
            if (context == null) {
                return null;
            }
            RecipeSystem<?> system = entry.system();
            if (system instanceof JeiCategoryRecipeSystem<?> jeiSystem) {
                IRecipeLayoutDrawable<?> layout = createLayout(
                    context,
                    entry,
                    jeiSystem.recipeType(),
                    entry.recipe(),
                    entry.id(),
                    cache
                );
                if (layout != null) {
                    return layout;
                }
            }
            for (RecipeType<?> recipeType : RecipeApi.instance().getJeiRecipeTypeForSystem(entry.systemId())) {
                IRecipeLayoutDrawable<?> layout = createLayout(
                    context,
                    entry,
                    recipeType,
                    entry.recipe(),
                    entry.id(),
                    cache
                );
                if (layout != null) {
                    return layout;
                }
                layout = createLayoutByRecipeId(context, entry, recipeType, entry.id(), cache);
                if (layout != null) {
                    return layout;
                }
                if (entry.recipe() instanceof VanillaBrewingRecipe nativeBrewing
                        && RecipeTypes.BREWING.equals(recipeType)) {
                    layout = createBrewingLayout(context, entry, nativeBrewing, cache);
                    if (layout != null) {
                        return layout;
                    }
                }
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    private static <T> @Nullable IRecipeLayoutDrawable<T> createLayout(
        LayoutContext context,
        RecipeEntry<?> entry,
        RecipeType<T> recipeType,
        Object recipe,
        @Nullable ResourceLocation preferredId,
        boolean cache
    ) {
        if (!recipeType.getRecipeClass().isInstance(recipe)) {
            return null;
        }
        var category = context.manager().getRecipeCategory(recipeType);
        T typedRecipe = recipeType.getRecipeClass().cast(recipe);
        @Nullable
        ResourceLocation recipeId = preferredId == null ? category.getRegistryName(typedRecipe) : preferredId;
        if (JeiRecipeLayoutResolver.shouldSkipLayout(recipeType, category, typedRecipe, recipeId)) {
            return null;
        }
        Supplier<@Nullable IRecipeLayoutDrawable<?>> factory = () -> context.manager()
                .createRecipeLayoutDrawable(
                    category,
                    typedRecipe,
                    context.focusFactory().getEmptyFocusGroup(),
                    context.recipePreviewBackground(),
                    recipePreviewBorderSize
                ).orElse(null);
        if (!cache) {
            try {
                @SuppressWarnings("unchecked")
                IRecipeLayoutDrawable<T> created = (IRecipeLayoutDrawable<T>) factory.get();
                return created;
            } catch (RuntimeException | LinkageError ignored) {
                JeiRecipeLayoutResolver.rememberLayoutFailure(recipeType, typedRecipe, recipeId);
                return null;
            }
        }
        LayoutCacheKey key = recipeId == null
                ? LayoutCacheKey.create(entry)
                : LayoutCacheKey.create(recipeType, recipeId);
        try {
            @SuppressWarnings("unchecked")
            IRecipeLayoutDrawable<T> cached = (IRecipeLayoutDrawable<T>) cachedLayout(key, factory);
            return cached;
        } catch (RuntimeException | LinkageError ignored) {
            JeiRecipeLayoutResolver.rememberLayoutFailure(recipeType, typedRecipe, recipeId);
            return null;
        }
    }

    private static <T> @Nullable IRecipeLayoutDrawable<T> createLayoutByRecipeId(
        LayoutContext context,
        RecipeEntry<?> entry,
        RecipeType<T> recipeType,
        @Nullable ResourceLocation id,
        boolean cache
    ) {
        if (id == null) {
            return null;
        }
        IRecipeCategory<T> category = context.manager().getRecipeCategory(recipeType);
        return context.manager().createRecipeLookup(recipeType).get()
                .filter(candidate -> id.equals(category.getRegistryName(candidate))).findFirst()
                .map(candidate -> createLayout(context, entry, recipeType, candidate, id, cache)).orElse(null);
    }

    private static @Nullable IRecipeLayoutDrawable<IJeiBrewingRecipe> createBrewingLayout(
        LayoutContext context,
        RecipeEntry<?> entry,
        VanillaBrewingRecipe nativeBrewing,
        boolean cache
    ) {
        ItemStack expectedOutput = nativeBrewing.output();
        ItemStack expectedInput = nativeBrewing.primaryInput();
        return context.manager().createRecipeLookup(RecipeTypes.BREWING).get()
                .filter(candidate -> ItemStack.isSameItemSameComponents(candidate.getPotionOutput(), expectedOutput))
                .filter(
                    candidate -> expectedInput.isEmpty()
                            || candidate.getPotionInputs().stream()
                                    .anyMatch(in -> ItemStack.isSameItemSameComponents(in, expectedInput))
                )
                .filter(
                    candidate -> candidate.getIngredients().isEmpty()
                            || candidate.getIngredients().stream().anyMatch(nativeBrewing.reagent()::test)
                )
                .findFirst()
                .map(candidate -> createLayout(context, entry, RecipeTypes.BREWING, candidate, entry.id(), cache))
                .orElse(null);
    }

    private static @Nullable IRecipeLayoutDrawable<?> cachedLayout(
        LayoutCacheKey key,
        Supplier<@Nullable IRecipeLayoutDrawable<?>> factory
    ) {
        synchronized (layoutCache) {
            IRecipeLayoutDrawable<?> existing = layoutCache.get(key);
            if (existing != null) {
                return existing;
            }
        }
        IRecipeLayoutDrawable<?> created = factory.get();
        if (created == null) {
            return null;
        }
        synchronized (layoutCache) {
            IRecipeLayoutDrawable<?> existing = layoutCache.get(key);
            if (existing != null) {
                return existing;
            }
            layoutCache.put(key, created);
            return created;
        }
    }

    private static @Nullable LayoutContext layoutContextOrNull() {
        IRecipeManager manager = CirrusJeiPlugin.recipeManagerOrNull();
        IFocusFactory focusFactory = CirrusJeiPlugin.focusFactoryOrNull();
        if (manager == null || focusFactory == null) {
            return null;
        }
        return new LayoutContext(manager, focusFactory);
    }

    public static void tickLayoutOncePerClientTick(IRecipeLayoutDrawable<?> layout) {
        long tick = Util.getMillis() / 50L;
        synchronized (layoutTickCache) {
            Long lastTick = layoutTickCache.get(layout);
            if (lastTick != null && lastTick == tick) {
                return;
            }
            layoutTickCache.put(layout, tick);
        }
        layout.tick();
    }

    private record LayoutContext(IRecipeManager manager, IFocusFactory focusFactory) {
        private IScalableDrawable recipePreviewBackground() {
            return recipePreviewBackground;
        }
    }

    private static final class CirrusRecipePreviewBackground implements IScalableDrawable {
        @Override
        public void draw(GuiGraphics guiGraphics, int xOffset, int yOffset, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            WorkbenchThemeMode mode = WorkbenchThemeMode.defaultMode();
            try {
                WorkbenchThemeMode configured = ExecutionOverlayClientConfig.workbenchTheme();
                if (configured != null) {
                    mode = configured;
                }
            } catch (RuntimeException | LinkageError ignored) {}
            CirrusPalette p = CirrusPalette.of(mode);
            int outer = OreUiPaint.outerInk(p);
            int fill = p.recessedSurface();
            int border = OreUiPaint.cardDivider(p);
            guiGraphics.fill(xOffset, yOffset, xOffset + width, yOffset + height, outer);
            if (width > 2 && height > 2) {
                guiGraphics.fill(xOffset + 1, yOffset + 1, xOffset + width - 1, yOffset + height - 1, border);
            }
            if (width > 4 && height > 4) {
                guiGraphics.fill(xOffset + 2, yOffset + 2, xOffset + width - 2, yOffset + height - 2, fill);
            }
        }
    }

    private interface LayoutCacheKey {
        static LayoutCacheKey create(RecipeEntry<?> entry) {
            return new RecipeEntryLayoutCacheKey(entry);
        }

        static LayoutCacheKey create(RecipeType<?> recipeType, ResourceLocation recipeId) {
            return new RecipeIdLayoutCacheKey(recipeType, recipeId);
        }
    }

    private record RecipeIdLayoutCacheKey(RecipeType<?> recipeType, ResourceLocation recipeId)
            implements
                LayoutCacheKey {}

    private static final class RecipeEntryLayoutCacheKey implements LayoutCacheKey {
        private final RecipeSystem<?> system;
        private final Object recipe;
        private final int hash;

        private RecipeEntryLayoutCacheKey(RecipeEntry<?> entry) {
            this.system = entry.system();
            this.recipe = entry.recipe();
            this.hash = 31 * entry.systemId().hashCode() + recipeHash(entry.system(), entry.recipe());
        }

        @Override
        public boolean equals(Object object) {
            if (this == object) {
                return true;
            }
            return object instanceof RecipeEntryLayoutCacheKey other
                    && system == other.system
                    && sameRecipe(system, recipe, other.recipe);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    @SuppressWarnings("unchecked")
    private static <R> boolean sameRecipe(RecipeSystem<R> system, Object left, Object right) {
        return system.sameRecipe((R) left, (R) right);
    }

    @SuppressWarnings("unchecked")
    private static <R> int recipeHash(RecipeSystem<R> system, Object recipe) {
        return system.hash((R) recipe);
    }

    private static final class Client implements ClientTooltipComponent {
        private static final int maxTooltipPreviewWidth = 220;
        private static final int maxTooltipPreviewHeight = 136;
        private static final int minTooltipPreviewWidth = 96;
        private static final int minTooltipPreviewHeight = 64;

        private final JeiRecipeTooltipComponent data;

        private Client(JeiRecipeTooltipComponent data) {
            this.data = data;
        }

        private float previewScale() {
            int rawW = Math.max(1, data.width());
            int rawH = Math.max(1, data.height());
            int viewW = 640;
            int viewH = 360;
            UiViewportScale active = UiScaleScope.current();
            if (active != null) {
                viewW = active.logicalWidth();
                viewH = active.logicalHeight();
            } else {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.getWindow() != null) {
                    viewW = Math.max(1, mc.getWindow().getGuiScaledWidth());
                    viewH = Math.max(1, mc.getWindow().getGuiScaledHeight());
                }
            }
            int budgetW = Math.max(minTooltipPreviewWidth, Math.min(maxTooltipPreviewWidth, Math.round(viewW * 0.45f)));
            int budgetH = Math.max(minTooltipPreviewHeight, Math.min(maxTooltipPreviewHeight, Math.round(viewH * 0.40f)));
            return Math.min(1.0f, Math.min(budgetW / (float) rawW, budgetH / (float) rawH));
        }

        @Override
        public int getWidth(Font font) {
            float scale = previewScale();
            return Math.max(1, Math.round(data.width() * scale)) + data.leftPadding();
        }

        @Override
        public int getHeight() {
            float scale = previewScale();
            return Math.max(1, Math.round(data.height() * scale));
        }

        @Override
        public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
            IRecipeLayoutDrawable<?> layout = data.layout();
            float scale = previewScale();
            if (scale >= 0.999f) {
                layout.setPosition(x + data.leftPadding() - data.borderOffsetX(), y - data.borderOffsetY());
                tickLayoutOncePerClientTick(layout);
                layout.drawRecipe(graphics, -1, -1);
                return;
            }
            graphics.pose().pushPose();
            graphics.pose().translate(x + data.leftPadding(), y, 0.0f);
            graphics.pose().scale(scale, scale, 1.0f);
            try {
                layout.setPosition(-data.borderOffsetX(), -data.borderOffsetY());
                tickLayoutOncePerClientTick(layout);
                layout.drawRecipe(graphics, -1, -1);
            } finally {
                graphics.pose().popPose();
            }
        }
    }
}
