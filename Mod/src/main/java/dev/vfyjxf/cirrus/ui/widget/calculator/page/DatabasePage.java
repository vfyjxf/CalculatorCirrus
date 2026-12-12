package dev.vfyjxf.cirrus.ui.widget.calculator.page;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.recipe.RecipeApi;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentVisual;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentVisualCache;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.api.recipe.database.CustomRecipeDatabase;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseCategoryTree;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseDefinition;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseKind;
import dev.vfyjxf.cirrus.api.recipe.database.DatabaseRecipeRef;
import dev.vfyjxf.cirrus.api.recipe.database.FileRecipeDatabaseRepository;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseCatalogCache;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseFailureRegistry;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseRecord;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseResult;
import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseWorkspace;
import dev.vfyjxf.cirrus.api.recipe.projection.ChanceNormalizationMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContextKey;
import dev.vfyjxf.cirrus.api.recipe.projection.GridSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.HeuristicCandidate;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectedRecipe;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionOverrideSnapshot;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionRuleOverride;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotChannel;
import dev.vfyjxf.cirrus.api.recipe.projection.context.BooleanProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.CalculatorProjectionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ChoiceProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.DatabaseProjectionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.context.LongProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextChoice;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextScope;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContexts;
import dev.vfyjxf.cirrus.api.recipe.projection.display.ProjectionDisplayModel;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.PipelineStepTrace;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionEffect;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.SlotDiff;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfile;
import dev.vfyjxf.cirrus.api.recipe.projection.profile.ProjectionProfileStore;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.search.SearchExpression;
import dev.vfyjxf.cirrus.api.search.SearchField;
import dev.vfyjxf.cirrus.api.search.SearchOperator;
import dev.vfyjxf.cirrus.api.search.SearchParseException;
import dev.vfyjxf.cirrus.api.search.SearchTerm;
import dev.vfyjxf.cirrus.api.search.SearchTexts;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionTargetRecipeState;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionOptions;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusScroll;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusThemeIcons;
import dev.vfyjxf.cirrus.ui.CirrusThemeTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiAsync;
import dev.vfyjxf.cirrus.ui.CirrusUiSound;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.overlay.ExecutionOverlayOpenState;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayUi;
import dev.vfyjxf.cirrus.ui.execution.tooltip.ExecutionRecipeTooltipPreview;
import dev.vfyjxf.cirrus.ui.execution.widget.ExecutionRecipeLayoutPreviewWidget;
import dev.vfyjxf.cirrus.ui.execution.widget.JeiRecipePreviewWidget;
import dev.vfyjxf.cirrus.ui.tooltip.RichTooltipComponent;
import dev.vfyjxf.cirrus.ui.widget.NumberInputWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorScreen;
import dev.vfyjxf.cirrus.ui.widget.calculator.CalculatorTargetRecipeState;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotsWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.RecipeDatabaseSuggestionSource;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchBoxWidget;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchSuggestion;
import dev.vfyjxf.cirrus.ui.widget.calculator.search.SearchSuggestionSource;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusButtonWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusCardWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusCheckboxWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusChoiceBoxWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusControlChrome;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusFittedTextWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusRowWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusScrollablePageWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusSectionWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusText;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusTextInputWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusWrappedTextWidget;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cirrus.ui.widget.toggle.sw.Slide;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchMode;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchShellContext;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cirrus.ui.workbench.copilot.DecisionIcons;
import dev.vfyjxf.cirrus.ui.workbench.flow.DagEdgeRenderer;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiMotion;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.projection.ProjectionDiffTemplate;
import dev.vfyjxf.cirrus.ui.workbench.projection.ProjectionDiffTemplates;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeGaugeRenderer;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisual;
import dev.vfyjxf.cirrus.ui.workbench.value.ValueTypeVisualRegistry;
import dev.vfyjxf.cirrus.util.NumberUtils;
import dev.vfyjxf.cloudlib.api.event.EventDispatch;
import dev.vfyjxf.cloudlib.api.math.FloatPos;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.effect.UIEffects;
import dev.vfyjxf.cloudlib.api.ui.floating.FloatingEffect;
import dev.vfyjxf.cloudlib.api.ui.floating.FloatingPlacement;
import dev.vfyjxf.cloudlib.api.ui.scroll.ScrollState;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyle;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import dev.vfyjxf.cloudlib.api.ui.texture.SizedTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import dev.vfyjxf.cloudlib.ui.widget.LabelWidget;
import dev.vfyjxf.cloudlib.util.Checks;
import dev.vfyjxf.taffy.style.Overflow;
import dev.vfyjxf.taffy.style.TaffyDimension;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.FMLPaths;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.flip;
import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.offset;
import static dev.vfyjxf.cloudlib.api.ui.floating.FloatingMiddlewares.shift;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignItemsCenter;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.alignItemsStretch;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.background;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.boxSizingBorderBox;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayDefault;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayFlex;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.displayNone;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexBasisPx;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexColumn;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexGrow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexNoWrap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexRow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.flexShrink;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.gap;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.heightOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.justifyCenter;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.marginLeft;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.maxWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minHeight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.minWidth;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.overflow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.padding;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.paddingRight;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeFull;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.widthOf;

public final class DatabasePage extends CirrusScrollablePageWidget {
    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Database");
    private static final int controlHeight = 18;
    private static final int toolbarIconButtonMinSize = 20;
    private static final int toolbarIconButtonInset = 2;
    private static final int databaseChoiceWidth = 78;
    private static final int createDatabaseButtonWidth = toolbarButtonWidth(
        CirrusTextures.Icon.Small.plus,
        CirrusTextures.Icon.Small.plusSelected
    );
    private static final int createDatabaseButtonHeight = toolbarButtonHeight(
        CirrusTextures.Icon.Small.plus,
        CirrusTextures.Icon.Small.plusSelected
    );
    private static final int createDatabaseEditorWidth = 118;
    private static final int createDatabaseNameFieldMinWidth = 58;
    private static final int deleteDatabaseButtonWidth = toolbarButtonWidth(
        CirrusTextures.Icon.delete,
        CirrusTextures.Icon.deleteSelected
    );
    private static final int deleteDatabaseButtonHeight = toolbarButtonHeight(
        CirrusTextures.Icon.delete,
        CirrusTextures.Icon.deleteSelected
    );
    private static final int sourcesButtonWidth = toolbarButtonWidth(
        CirrusTextures.Icon.databaseSelect,
        CirrusTextures.Icon.databaseUnselect
    );
    private static final int sourcesButtonHeight = toolbarButtonHeight(
        CirrusTextures.Icon.databaseSelect,
        CirrusTextures.Icon.databaseUnselect
    );
    private static final int viewButtonWidth = toolbarButtonWidth(
        CirrusTextures.Toggle.Switch.Calc.gridOn,
        CirrusTextures.Toggle.Switch.Calc.listOn
    );
    private static final int viewButtonHeight = toolbarButtonHeight(
        CirrusTextures.Toggle.Switch.Calc.gridOn,
        CirrusTextures.Toggle.Switch.Calc.listOn
    );
    private static final int sortButtonWidth = toolbarButtonWidth(
        CirrusTextures.Icon.Calc.Sort.number,
        CirrusTextures.Icon.Calc.Sort.numberPressed,
        CirrusTextures.Icon.Calc.Sort.id,
        CirrusTextures.Icon.Calc.Sort.idPressed,
        CirrusTextures.Icon.databaseUnselect,
        CirrusTextures.Icon.databaseSelect,
        CirrusTextures.Icon.contextUnselect,
        CirrusTextures.Icon.contextSelect
    );
    private static final int sortButtonHeight = toolbarButtonHeight(
        CirrusTextures.Icon.Calc.Sort.number,
        CirrusTextures.Icon.Calc.Sort.numberPressed,
        CirrusTextures.Icon.Calc.Sort.id,
        CirrusTextures.Icon.Calc.Sort.idPressed,
        CirrusTextures.Icon.databaseUnselect,
        CirrusTextures.Icon.databaseSelect,
        CirrusTextures.Icon.contextUnselect,
        CirrusTextures.Icon.contextSelect
    );
    private static final int sortDirectionButtonWidth = toolbarButtonWidth(
        CirrusTextures.Icon.sortAscending,
        CirrusTextures.Icon.sortDescending
    );
    private static final int sortDirectionButtonHeight = toolbarButtonHeight(
        CirrusTextures.Icon.sortAscending,
        CirrusTextures.Icon.sortDescending
    );
    private static final int sectionHeaderHeight = 16;
    private static final int sectionHeaderPaddingLeft = 6;
    private static final int sectionHeaderPaddingRight = 4;
    private static final int sourceSectionBodyPadding = 4;
    private static final int resultSectionBodyPadding = 3;
    private static final int resultCategoryHeaderHeight = 24;
    private static final int resultCategoryGroupPadding = 3;
    private static final int resultCategoryHeaderPaddingLeft = 6;
    private static final int resultCategoryHeaderPaddingRight = 5;
    private static final int resultCategoryCountWidth = 30;
    private static final int resultCategoryCountHeight = 14;
    private static final int resultCategoryCountPadding = 3;
    private static final int resultCategoryToggleSize = 18;
    private static final int resultCategoryToggleGap = 5;
    private static final int deleteConfirmPopupMinWidth = 176;
    private static final int deleteConfirmPopupHeight = 62;
    private static final int systemSourceRowMinWidth = 92;
    private static final int systemSourceRowMaxWidth = 210;
    private static final int systemSourceLayoutMaxWidth = 210;
    private static final int systemSourceGridGap = 4;
    private static final int systemSourceRowPadding = 2;
    private static final int systemSourceControlHeight = 34;
    private static final int systemSourceControlGap = 2;
    private static final int systemSourceLabelPaddingLeft = 3;
    private static final int systemSourceLabelPaddingRight = 2;
    private static final int systemSourceGroupHeaderHeight = 20;
    private static final int systemSourceGroupPadding = 3;
    private static final int tooltipEffectLimit = 4;
    private static final int gridCardPreferredWidth = 118;
    private static final int gridCardMinWidth = 104;
    private static final int gridCardHeight = 42;
    private static final int gridGap = 3;
    private static final float gridCardBasisPercent = 0.48f;
    private static final int gridBatchColumns = 2;
    private static final int listRowHeight = 32;
    private static final int listRowGap = 2;
    private static final int listRowHorizontalPadding = 3;
    private static final int listOutputSlotLimit = 3;
    private static final int listOutputSlotGap = 1;
    private static final int resultCardActionButtonSize = 18;
    private static final int resultCardActionButtonGap = 2;
    private static final int resultCardActionButtonInset = 2;
    private static final int resultCardActionColumnWidth = resultCardActionButtonSize * 2
            + resultCardActionButtonGap
            + resultCardActionButtonInset * 2;
    private static final int detailContentSlotLimit = 10;
    private static final int detailCardPadding = 5;
    private static final int detailIconButtonSize = 18;
    private static final int detailKvHeight = 18;
    private static final int detailKvKeyWidth = 72;
    private static final int detailContextRowHeight = 24;
    private static final int detailEffectRowHeight = 36;
    private static final int detailEffectGroupHeaderHeight = 16;
    private static final int detailEffectAmountWidth = 58;
    private static final int detailProjectionControlPanelWidth = 236;
    private static final int detailProjectionControlPanelHeight = 180;
    private static final int detailProjectionControlScrollbarWidth = 6;
    private static final int detailProjectionPluginRowHeight = 30;
    private static final int detailProjectionWorkspaceMinHeight = 180;
    private static final int detailProjectionRowPadding = 4;
    private static final int detailProjectionPanelGap = 8;
    private static final int detailProjectionControlMarginLeft = 3;
    private static final int systemRecipeSelectionRowHeight = 28;
    private static final int systemRecipeSelectionRowGap = 2;
    private static final int systemRecipeSelectionRowPadding = 3;
    private static final int systemRecipeSelectionActionGap = 4;
    private static final int systemRecipeActionButtonWidth = 20;

    private RecipeDatabaseIndex index;
    private RecipeDatabaseIndex systemCatalogIndex;
    private RecipeDatabaseWorkspace workspace;
    private final @Nullable FileRecipeDatabaseRepository repository;
    private final List<RecipeSystem<?>> systems;
    private final Map<Namespace, List<Namespace>> systemTags;
    private final List<ProjectionPlugin> projectionPlugins;
    private final List<ProjectionContextOption<?>> projectionContextOptions;
    private final ExecutionContext globalProjectionContext;
    private final @Nullable CalculatorProjectionContext calculatorProjectionContext;
    private final @Nullable Runnable recipeDetailBackAction;
    private final DatabasePageChrome pageChrome;
    private final Map<Namespace, Object> projectionContextValues = new LinkedHashMap<>();
    private final ProjectionProfileStore projectionProfileStore = ProjectionProfileStore.instance();
    private String activeProjectionProfileId = ProjectionProfile.defaultId;
    private boolean projectionProfileDirty;
    private String manualOverrideSlotKey = "";
    private ProjectionRuleOverride.Action manualOverrideAction = ProjectionRuleOverride.Action.durabilityTool;
    private long manualOverrideValue = 1L;
    private @Nullable ScrollState projectionControlScrollState;
    private @Nullable String projectionControlScrollRecipeKey;
    private Map<String, List<RecipeEntry<?>>> explicitEntries;
    private final boolean databaseScopedIndex;
    private String activeDatabaseId;
    private final WidgetGroup<Widget> toolbar;
    private final SearchBoxWidget searchBox;
    private final CirrusChoiceBoxWidget<String> databaseChoice;
    private final WidgetGroup<Widget> results;
    private final CirrusButtonWidget createDatabaseButton;
    private final WidgetGroup<Widget> createDatabaseEditor;
    private final CirrusTextInputWidget createDatabaseNameField;
    private final CirrusButtonWidget confirmCreateDatabaseButton;
    private final CirrusButtonWidget deleteDatabaseButton;
    private @Nullable DeleteConfirmPopover deleteConfirmPopover;
    private boolean closeDeletePopoverScheduled;
    private final CirrusButtonWidget sourcesButton;
    private final CirrusButtonWidget viewButton;
    private final CirrusButtonWidget sortButton;
    private final CirrusButtonWidget sortDirectionButton;
    private ViewMode viewMode = ViewMode.grid;
    private SortMode sortMode = SortMode.relevance;
    private SortDirection sortDirection = SortDirection.ascending;
    private boolean createDatabaseEditorOpen;
    private boolean sourcesPageOpen;
    private SourceFilterMode sourceFilterMode = SourceFilterMode.all;

    private enum SourceFilterMode {
        all, enabled, disabled
    }
    private @Nullable String pendingDeleteDatabaseId;
    private @Nullable Namespace selectedSystemRecipeSource;
    private @Nullable RecipeDatabaseRecord selectedRecipeDetail;
    public enum RecipeDetailOrigin {
        databaseList,
        plannerProjection
    }

    private @Nullable RecipeEntry<?> pendingOpenRecipe;
    private @Nullable CompiledRecipeKey pendingOpenRecipeKey;
    private @Nullable Runnable pendingOpenRecipeBackAction;
    private RecipeDetailOrigin pendingOpenRecipeOrigin = RecipeDetailOrigin.databaseList;
    private @Nullable Runnable temporaryDetailBackAction;
    private RecipeDetailOrigin detailOrigin = RecipeDetailOrigin.databaseList;
    private @Nullable Namespace selectedProjectionPluginId;
    private @Nullable Boolean systemRecipeDragSelection;
    private boolean systemRecipeDragged;
    private boolean activeIndexDirty;
    private boolean rebuildActiveIndexScheduled;
    private boolean applyQueryScheduled;
    private boolean asyncIndexBuildEnabled;
    private long indexBuildRequestId;
    private @Nullable CompletableFuture<IndexBuildResult> pendingIndexBuild;
    private @Nullable DatabaseIndexBuildProgress indexBuildProgress;
    private @Nullable LabelWidget indexProgressStatusLabel;
    private String indexProgressStatusText = "";
    private long queryRequestId;
    private @Nullable CompletableFuture<QueryBuildResult> pendingQueryBuild;
    private @Nullable QueryBuildResult lastAppliedResult;
    private boolean preserveScrollOnNextApply;
    private boolean restoreSavedScrollOnNextApply;
    private @Nullable ScrollSnapshot pendingScrollRestore;
    private int pendingScrollRestoreTicks;
    private final Map<String, ScrollSnapshot> savedScrollPositions = new LinkedHashMap<>();
    private final DatabaseViewStateStore viewStateStore = DatabaseViewStateStore.forRuntime();
    private final Set<String> collapsedResultCategories = new LinkedHashSet<>();
    private int visibleResultCount;
    private int visibleSystemRecipeSelectionCount;
    private int visibleRecipeDetailEffectCount;
    private int visibleRecipeDetailPluginCount;
    private int visibleRecipeDetailSectionCount;
    private boolean visibleRecipeDetailJeiPreview;
    private boolean projectionEffectsMerged = true;
    private boolean projectionDiffShowAll = true;
    private Map<Namespace, List<ProjectionContextOption<?>>> visibleProjectionOptionsByPlugin = Map.of();
    private @Nullable String activeCategoryFilter;
    private QuickFeatureFilter quickFeatureFilter = QuickFeatureFilter.all;
    private @Nullable TargetDemand contentFocus;
    private ContentFocusRole contentFocusRole = ContentFocusRole.output;

    public enum ContentFocusRole {
        output, input, any
    }
    private final List<Runnable> explorerListeners = new ArrayList<>();
    private @Nullable RecipeDatabaseIndex cachedTreeIndex;
    private List<DatabaseCategoryTree.CategoryNode> cachedSystemTree = List.of();
    private List<DatabaseCategoryTree.CategoryNode> cachedTagTree = List.of();
    private List<DatabaseCategoryTree.CategoryNode> cachedModTree = List.of();

    public record ExplorerCategorySummary(String key, String label, int count, String namespace) {}

    public enum QuickFeatureFilter {
        all("cirrus.ui.workbench.database.filter_all"),
        multiOutput("cirrus.ui.workbench.database.filter_multi_out"),
        simpleInputs("cirrus.ui.workbench.database.filter_simple"),
        withClauses("cirrus.ui.workbench.database.filter_special");

        private final String key;

        QuickFeatureFilter(String key) {
            this.key = key;
        }

        public String label() {
            return Component.translatable(key).getString();
        }
    }

    public @Nullable String activeCategoryFilter() {
        return activeCategoryFilter;
    }

    public void setActiveCategoryFilter(@Nullable String filterKey) {
        String normalized = (filterKey == null || filterKey.isBlank()) ? null : filterKey;
        if (Objects.equals(this.activeCategoryFilter, normalized)) {
            return;
        }
        this.activeCategoryFilter = normalized;
        if (selectedRecipeDetail != null || selectedSystemRecipeSource != null || sourcesPageOpen) {
            selectedRecipeDetail = null;
            selectedSystemRecipeSource = null;
            sourcesPageOpen = false;
        }
        applyQuery();
        notifyExplorerListeners();
    }

    public @Nullable TargetDemand contentFocus() {
        return contentFocus;
    }

    public ContentFocusRole contentFocusRole() {
        return contentFocusRole;
    }

    public void setContentFocus(@Nullable TargetDemand demand, ContentFocusRole role) {
        this.contentFocus = demand;
        this.contentFocusRole = role == null ? ContentFocusRole.output : role;
        if (demand != null) {
            this.selectedRecipeDetail = null;
            this.selectedSystemRecipeSource = null;
            this.sourcesPageOpen = false;
        }
        applyQuery();
        notifyExplorerListeners();
    }

    public void setContentFocusRole(ContentFocusRole role) {
        ContentFocusRole next = role == null ? ContentFocusRole.output : role;
        if (this.contentFocusRole == next) {
            return;
        }
        this.contentFocusRole = next;
        applyQuery();
        notifyExplorerListeners();
    }

    public void clearContentFocus() {
        if (this.contentFocus == null) {
            return;
        }
        this.contentFocus = null;
        applyQuery();
        notifyExplorerListeners();
    }

    public QuickFeatureFilter quickFeatureFilter() {
        return quickFeatureFilter;
    }

    public void setQuickFeatureFilter(QuickFeatureFilter filter) {
        QuickFeatureFilter next = filter == null ? QuickFeatureFilter.all : filter;
        if (this.quickFeatureFilter == next) {
            return;
        }
        this.quickFeatureFilter = next;
        applyQuery();
        notifyExplorerListeners();
    }

    public int totalIndexedRecipeCount() {
        return index == null ? 0 : index.records().size();
    }

    public int visibleResultCount() {
        return visibleResultCount;
    }

    public boolean inSubPage() {
        return selectedRecipeDetail != null || selectedSystemRecipeSource != null || sourcesPageOpen;
    }

    public void addExplorerListener(Runnable listener) {
        if (listener != null && !explorerListeners.contains(listener)) {
            explorerListeners.add(listener);
        }
    }

    public void removeExplorerListener(Runnable listener) {
        explorerListeners.remove(listener);
    }

    private void notifyExplorerListeners() {
        for (Runnable listener : List.copyOf(explorerListeners)) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // Explorer listeners must never interrupt database updates.
            }
        }
    }

    private void ensureCategoryTreesCached() {
        if (cachedTreeIndex == index) {
            return;
        }
        cachedTreeIndex = index;
        if (index == null || index.records().isEmpty()) {
            cachedSystemTree = List.of();
            cachedTagTree = List.of();
            cachedModTree = List.of();
            return;
        }
        DatabaseCategoryTree.CategoryTrees trees = index.categoryTrees();
        cachedSystemTree = trees.systemTree();
        cachedTagTree = trees.tagTree();
        cachedModTree = trees.modTree();
    }

    public List<DatabaseCategoryTree.CategoryNode> systemCategoryTree() {
        ensureCategoryTreesCached();
        return cachedSystemTree;
    }

    public List<DatabaseCategoryTree.CategoryNode> tagCategoryTree() {
        ensureCategoryTreesCached();
        return cachedTagTree;
    }

    public List<DatabaseCategoryTree.CategoryNode> modCategoryTree() {
        ensureCategoryTreesCached();
        return cachedModTree;
    }

    public String categoryBreadcrumb(@Nullable String filterKey) {
        if (filterKey == null || filterKey.isBlank()) {
            return Component.translatable("cirrus.ui.workbench.database.all_recipes").getString();
        }
        ensureCategoryTreesCached();
        String found = DatabaseCategoryTree.findBreadcrumb(cachedSystemTree, filterKey);
        if (found != null) {
            return found;
        }
        found = DatabaseCategoryTree.findBreadcrumb(cachedTagTree, filterKey);
        if (found != null) {
            return Component.translatable("cirrus.ui.workbench.database.crumb_tag", found).getString();
        }
        found = DatabaseCategoryTree.findBreadcrumb(cachedModTree, filterKey);
        if (found != null) {
            return Component.translatable("cirrus.ui.workbench.database.crumb_mod", found).getString();
        }
        return filterKey;
    }

    public List<ExplorerCategorySummary> systemCategories() {
        if (index == null || index.records().isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> namespaces = new LinkedHashMap<>();
        for (RecipeDatabaseRecord record : index.records()) {
            Namespace sysId = record.recipe().systemId();
            String key = "sys:" + sysId;
            counts.merge(key, 1, Integer::sum);
            namespaces.putIfAbsent(key, sysId.root());
        }
        Map<String, String> baseLabels = new LinkedHashMap<>();
        Map<String, Integer> labelFreq = new LinkedHashMap<>();
        for (var entry : counts.entrySet()) {
            String rawId = entry.getKey().substring(4);
            String base = CoPilotPaint.humanizeId(rawId);
            baseLabels.put(entry.getKey(), base);
            labelFreq.merge(base, 1, Integer::sum);
        }
        List<ExplorerCategorySummary> list = new ArrayList<>(counts.size());
        for (var entry : counts.entrySet()) {
            String key = entry.getKey();
            String ns = namespaces.getOrDefault(key, "minecraft");
            String base = baseLabels.getOrDefault(key, key);
            String display = labelFreq.getOrDefault(base, 0) > 1 ? base + " (" + shortSourceLabel(ns) + ")" : base;
            list.add(new ExplorerCategorySummary(key, display, entry.getValue(), ns));
        }
        list.sort(
            Comparator.comparingInt(ExplorerCategorySummary::count).reversed()
                    .thenComparing(ExplorerCategorySummary::label)
        );
        return List.copyOf(list);
    }

    private static String shortSourceLabel(String namespace) {
        if ("minecraft".equals(namespace)) {
            return "Vanilla";
        }
        if ("jei".equalsIgnoreCase(namespace)) {
            return "JEI";
        }
        return CoPilotPaint.humanizeId(namespace);
    }

    public List<ExplorerCategorySummary> modCategories() {
        if (index == null || index.records().isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RecipeDatabaseRecord record : index.records()) {
            String ns = namespaceOfRecord(record);
            counts.merge(ns, 1, Integer::sum);
        }
        List<ExplorerCategorySummary> list = new ArrayList<>(counts.size());
        for (var entry : counts.entrySet()) {
            String ns = entry.getKey();
            list.add(new ExplorerCategorySummary("mod:" + ns, CoPilotPaint.humanizeId(ns), entry.getValue(), ns));
        }
        list.sort(
            Comparator.comparingInt(ExplorerCategorySummary::count).reversed()
                    .thenComparing(ExplorerCategorySummary::label)
        );
        return List.copyOf(list);
    }

    private static String namespaceOfRecord(RecipeDatabaseRecord record) {
        return DatabaseCategoryTree.ownerNamespace(record);
    }

    private static boolean matchesFeatureFilter(RecipeDatabaseRecord record, QuickFeatureFilter filter) {
        if (filter == null || filter == QuickFeatureFilter.all) {
            return true;
        }
        RecipeProjection projection = record.projection();
        if (projection == null) {
            return false;
        }
        return switch (filter) {
            case all -> true;
            case multiOutput -> projection.outputs().size() > 1;
            case simpleInputs -> projection.inputs().size() <= 2;
            case withClauses -> {
                boolean special = !projection.tags().isEmpty() || !projection.localEffects().isEmpty();
                if (!special) {
                    for (ProjectionSlot<OutputContent> out : projection.outputs()) {
                        if (!out.tags().isEmpty() || !out.attributes().isEmpty()) {
                            special = true;
                            break;
                        }
                    }
                }
                if (!special) {
                    for (ProjectionSlot<InputContent> in : projection.inputs()) {
                        if (!in.tags().isEmpty() || !in.attributes().isEmpty()) {
                            special = true;
                            break;
                        }
                    }
                }
                yield special;
            }
        };
    }

    private static boolean matchesContentFocus(
        RecipeDatabaseRecord record,
        @Nullable TargetDemand focus,
        ContentFocusRole role
    ) {
        if (focus == null || focus.resource() == null) {
            return true;
        }
        RecipeProjection projection = record.projection();
        if (projection == null) {
            return false;
        }
        StackKey targetKey = focus.resource();
        ContentFocusRole effectiveRole = role == null ? ContentFocusRole.output : role;
        boolean checkOut = effectiveRole == ContentFocusRole.output || effectiveRole == ContentFocusRole.any;
        boolean checkIn = effectiveRole == ContentFocusRole.input || effectiveRole == ContentFocusRole.any;
        if (checkOut) {
            for (ProjectionSlot<OutputContent> slot : projection.outputs()) {
                if (contentMatchesKey(slot.content(), targetKey)) {
                    return true;
                }
            }
        }
        if (checkIn) {
            for (ProjectionSlot<InputContent> slot : projection.inputs()) {
                if (contentMatchesKey(slot.content(), targetKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean contentMatchesKey(@Nullable RecipeContent content, StackKey targetKey) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        if (content instanceof StackContent<?, ?> stackContent) {
            var stack = stackContent.content();
            if (stack != null && !stack.isEmpty()) {
                var key = CirrusContentBridge.toConcreteKey(stack);
                if (key.isPresent() && key.get().equals(targetKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int toolbarButtonWidth(SizedTexture... textures) {
        int width = toolbarIconButtonMinSize;
        for (SizedTexture texture : textures) {
            width = Math.max(width, texture.width() + toolbarIconButtonInset * 2);
        }
        return width;
    }

    private static int toolbarButtonHeight(SizedTexture... textures) {
        int height = toolbarIconButtonMinSize;
        for (SizedTexture texture : textures) {
            height = Math.max(height, texture.height() + toolbarIconButtonInset * 2);
        }
        return height;
    }

    public DatabasePage() {
        this(buildContextFromApi());
    }

    public DatabasePage(RecipeDatabaseIndex index) {
        this(fixedContext(index));
    }

    public DatabasePage(
        RecipeDatabaseWorkspace workspace,
        List<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags
    ) {
        this(workspaceContext(workspace, systems, systemTags, Map.of(), null));
    }

    public static DatabasePage calculatorProjection(
        RecipeEntry<?> recipe,
        int times,
        long version,
        Runnable recipeDetailBackAction
    ) {
        RecipeDatabaseIndex index = calculatorProjectionIndex(recipe);
        DatabaseContext baseContext = ExecutionOverlayClientConfig.calculatorProjectionUsesGlobalDatabase()
                ? buildContextFromApi().withFixedIndex(index)
                : calculatorProjectionLocalContext(index);
        return calculatorProjection(baseContext, recipe, times, version, recipeDetailBackAction);
    }

    public static DatabasePage calculatorProjection(
        RecipeDatabaseIndex index,
        RecipeEntry<?> recipe,
        int times,
        long version,
        Runnable recipeDetailBackAction
    ) {
        return calculatorProjection(fixedContext(index), recipe, times, version, recipeDetailBackAction);
    }

    private static DatabasePage calculatorProjection(
        DatabaseContext baseContext,
        RecipeEntry<?> recipe,
        int times,
        long version,
        Runnable recipeDetailBackAction
    ) {
        DatabaseContext context = baseContext
                .withCalculatorProjectionContext(
                    new CalculatorProjectionContext(Checks.checkNotNull(recipe, "recipe"), times, version)
                ).withRecipeDetailBackAction(Checks.checkNotNull(recipeDetailBackAction, "recipeDetailBackAction"))
                .withPageChrome(DatabasePageChrome.projectionDetail);
        return new DatabasePage(context);
    }

    private DatabasePage(DatabaseContext context) {
        this.workspace = Checks.checkNotNull(context.workspace(), "workspace");
        this.repository = context.repository();
        this.systems = context.systems();
        this.systemTags = context.systemTags();
        this.projectionPlugins = context.projectionPlugins().stream()
                .sorted(Comparator.comparing(plugin -> plugin.id().toString())).toList();
        this.projectionContextOptions = context.projectionContextOptions().stream()
                .sorted(Comparator.comparing(option -> option.id().toString())).toList();
        this.globalProjectionContext = context.globalProjectionContext();
        this.calculatorProjectionContext = context.calculatorProjectionContext();
        this.recipeDetailBackAction = context.recipeDetailBackAction();
        this.pageChrome = context.pageChrome();
        this.collapsedResultCategories.addAll(viewStateStore.collapsedResultCategories());
        useStyle(sizeFull(), flexColumn(), minWidth(0), minHeight(0));
        setTickable(true);
        for (ProjectionPlugin plugin : projectionPlugins) {
            projectionContextValues.put(plugin.id(), plugin.enabledKey().defaultValue());
        }
        for (ProjectionContextOption<?> option : projectionContextOptions) {
            projectionContextValues.put(option.id(), option.defaultValue());
        }
        this.selectedProjectionPluginId = null;
        this.databaseScopedIndex = context.databaseScopedIndex();
        this.asyncIndexBuildEnabled = databaseScopedIndex
                && context.asyncIndexBuild()
                && pageChrome == DatabasePageChrome.databaseBrowser;
        this.explicitEntries = !databaseScopedIndex
                ? copyExplicitEntries(context.explicitEntries())
                : asyncIndexBuildEnabled
                        ? copyExplicitEntries(context.explicitEntries())
                        : resolveExplicitEntries(workspace, systems, context.explicitEntries());
        boolean warmCatalogHit = false;
        if (databaseScopedIndex && asyncIndexBuildEnabled) {
            RecipeDatabaseIndex warmCatalog = workspace.activeDatabase().builtin()
                    ? RecipeDatabaseCatalogCache
                            .peekCached(systems, systemTags, RecipeDatabaseFailureRegistry.shared())
                    : null;
            if (warmCatalog != null) {
                this.systemCatalogIndex = warmCatalog;
                this.index = warmCatalog;
                warmCatalogHit = true;
            } else {
                this.systemCatalogIndex = RecipeDatabaseIndex.ofRecords(List.of());
                this.index = RecipeDatabaseIndex.ofRecords(List.of());
            }
        } else if (databaseScopedIndex) {
            RecipeDatabaseIndex catalogIndex = buildSystemCatalogIndex(systems, systemTags);
            this.systemCatalogIndex = catalogIndex;
            this.index = workspace.activeDatabase().builtin()
                    ? catalogIndex
                    : buildActiveIndex(workspace, systems, systemTags, explicitEntries, catalogIndex);
        } else {
            this.systemCatalogIndex = RecipeDatabaseIndex.ofRecords(List.of());
            this.index = Checks.checkNotNull(context.index(), "index");
        }
        this.activeDatabaseId = workspace.activeDatabaseId();

        onMouseClicked((input, bubble) -> {
            settlePageScrollForInteraction();
            return EventDispatch.pass;
        }, false);
        onMouseReleased((input, bubble) -> {
            settlePageScrollForInteraction();
            return EventDispatch.pass;
        }, false);

        toolbar = new WidgetGroup<>();
        toolbar.useStyle(flexRow(), gap(4), minWidth(0), UIStyles.zIndex(40), alignItemsCenter());
        searchBox = new SearchBoxWidget().setPlaceholder(CirrusLangs.Calculator.Database.search)
                .tooltip(this::searchTooltip).suggestionViewport(this::scrollViewportSceneBounds)
                .suggestionSource(new RecipeDatabaseSuggestionSource(index))
                .onQueryChanged(ignored -> requestApplyQuery()).onEnterPressed(ignored -> applyQuery());
        searchBox.useStyle(flexGrow(1), flexShrink(1), heightOf(controlHeight), minWidth(82), UIStyles.zIndex(60));
        toolbar.addWidget(searchBox);

        databaseChoice = new CirrusChoiceBoxWidget<String>(databaseChoiceWidth).tooltip(this::databaseChoiceTooltip)
                .onChanged(this::setActiveDatabase);
        for (CustomRecipeDatabase database : workspace.customDatabases()) {
            databaseChoice.option(database.id(), displayName(database));
        }
        databaseChoice.value(activeDatabaseId);
        databaseChoice.useStyle(sizeOf(databaseChoiceWidth, controlHeight), flexShrink(0), UIStyles.zIndex(20));
        toolbar.addWidget(databaseChoice);

        createDatabaseButton = new CirrusButtonWidget(createDatabaseButtonWidth, createDatabaseButtonHeight)
                .icon(CirrusTextures.Icon.Small.plus, CirrusTextures.Icon.Small.plusSelected)
                .tooltip(this::createDatabaseTooltip).clickSound(true).selected(() -> createDatabaseEditorOpen)
                .onPress(this::toggleCreateDatabaseEditor);
        createDatabaseButton.useStyle(
            sizeOf(createDatabaseButtonWidth, createDatabaseButtonHeight),
            flexShrink(0),
            UIStyles.zIndex(20)
        );
        toolbar.addWidget(createDatabaseButton);

        createDatabaseEditor = new WidgetGroup<>();
        createDatabaseEditor.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(2),
            widthOf(createDatabaseEditorWidth),
            minWidth(createDatabaseNameFieldMinWidth + createDatabaseButtonWidth + 2),
            flexShrink(1),
            displayNone(),
            UIStyles.zIndex(20)
        );
        createDatabaseNameField = new CirrusTextInputWidget()
                .setPlaceholder(CirrusLangs.Calculator.Database.createNamePlaceholder).maxLength(48)
                .tooltip(this::createDatabaseNameTooltip).onTextChanged(ignored -> updateCreateDatabaseConfirmState())
                .onEnterPressed(ignored -> confirmCreateDatabase());
        createDatabaseNameField.useStyle(
            heightOf(controlHeight),
            minWidth(createDatabaseNameFieldMinWidth),
            flexGrow(1),
            flexShrink(1),
            UIStyles.zIndex(20)
        );
        createDatabaseEditor.addWidget(createDatabaseNameField);

        confirmCreateDatabaseButton = new CirrusButtonWidget(createDatabaseButtonWidth, createDatabaseButtonHeight)
                .icon(CirrusTextures.Icon.finished).tooltip(this::confirmCreateDatabaseTooltip).clickSound(true)
                .onPress((Runnable) this::confirmCreateDatabase);
        confirmCreateDatabaseButton.useStyle(
            sizeOf(createDatabaseButtonWidth, createDatabaseButtonHeight),
            flexShrink(0),
            UIStyles.zIndex(20)
        );
        createDatabaseEditor.addWidget(confirmCreateDatabaseButton);
        toolbar.addWidget(createDatabaseEditor);
        setCreateDatabaseEditorOpen(false);

        deleteDatabaseButton = new CirrusButtonWidget(deleteDatabaseButtonWidth, deleteDatabaseButtonHeight)
                .icon(CirrusTextures.Icon.delete, CirrusTextures.Icon.deleteSelected)
                .tooltip(this::deleteDatabaseTooltip).clickSound(true).selected(this::deleteConfirmPendingForActive)
                .onPress(this::requestDeleteActiveDatabase);
        deleteDatabaseButton.useStyle(
            sizeOf(deleteDatabaseButtonWidth, deleteDatabaseButtonHeight),
            flexShrink(0),
            UIStyles.zIndex(20)
        );
        toolbar.addWidget(deleteDatabaseButton);

        sourcesButton = new CirrusButtonWidget(sourcesButtonWidth, sourcesButtonHeight)
                .iconSupplier(
                    () -> sourcesPageOpen || selectedSystemRecipeSource != null
                            ? CirrusTextures.Icon.databaseSelect
                            : CirrusTextures.Icon.databaseUnselect
                ).tooltip(this::sourcesTooltip).clickSound(true)
                .selected(() -> sourcesPageOpen || selectedSystemRecipeSource != null).onPress(this::openSourcesPage);
        sourcesButton.useStyle(sizeOf(sourcesButtonWidth, sourcesButtonHeight), flexShrink(0), UIStyles.zIndex(20));
        toolbar.addWidget(sourcesButton);

        viewButton = new CirrusButtonWidget(viewButtonWidth, viewButtonHeight).iconSupplier(() -> {
            boolean dark = CirrusUiTheme.isDark(this);
            if (viewMode == ViewMode.grid) {
                return dark ? CirrusTextures.Toggle.Switch.Calc.gridOn : CirrusTextures.Toggle.Switch.Calc.gridOff;
            }
            return dark ? CirrusTextures.Toggle.Switch.Calc.listOn : CirrusTextures.Toggle.Switch.Calc.listOff;
        }).tooltip(this::viewTooltip).clickSound(true).onPress(this::toggleViewMode);
        viewButton.useStyle(sizeOf(viewButtonWidth, viewButtonHeight), flexShrink(0), UIStyles.zIndex(20));
        toolbar.addWidget(viewButton);

        sortButton = new CirrusButtonWidget(sortButtonWidth, sortButtonHeight)
                .icon(sortMode.icon(), sortMode.hoverIcon()).tooltip(this::sortTooltip).clickSound(true)
                .onPress(this::cycleSortMode);
        sortButton.useStyle(sizeOf(sortButtonWidth, sortButtonHeight), flexShrink(0), UIStyles.zIndex(20));
        toolbar.addWidget(sortButton);

        sortDirectionButton = new CirrusButtonWidget(sortDirectionButtonWidth, sortDirectionButtonHeight).iconSupplier(
            () -> sortDirection == SortDirection.ascending
                    ? CirrusTextures.Icon.sortAscending
                    : CirrusTextures.Icon.sortDescending
        ).tooltip(this::sortDirectionTooltip).clickSound(true).onPress(this::toggleSortDirection);
        sortDirectionButton.useStyle(
            sizeOf(sortDirectionButtonWidth, sortDirectionButtonHeight),
            flexShrink(0),
            UIStyles.zIndex(20)
        );
        toolbar.addWidget(sortDirectionButton);
        if (browserChromeVisible()) {
            addWidget(toolbar);
        } else {
            toolbar.useStyle(displayNone());
            toolbar.setVisible(false).setActive(false).setInteractive(false);
        }

        results = addVerticalList(3);
        deleteDatabaseButton.setClickGroup(deleteDatabaseButton);
        onMount((scene, mountCtx, handle) -> {
            applyCompletedQueryBuild();
            boolean resultsMissing = results.children().isEmpty()
                    && pendingQueryBuild == null
                    && selectedSystemRecipeSource == null
                    && !sourcesPageOpen;
            if (refreshOnRemount || resultsMissing) {
                refreshOnRemount = false;
                scheduleApplyQueryOnScene(scene);
            }
            if (deleteConfirmPendingForActive()) {
                openDeleteConfirmPopover();
            }
        });
        onUnmount(() -> {
            closeDeleteConfirmPopoverNow();
            if (applyQueryScheduled) {
                applyQueryScheduled = false;
                queryScheduleToken++;
                refreshOnRemount = true;
            }
        });
        syncControls();
        if (asyncIndexBuildEnabled && !warmCatalogHit) {
            startIndexBuild(true);
        } else {
            applyQuery();
        }
    }

    private boolean refreshOnRemount;
    private long queryScheduleToken;

    private void openDeleteConfirmPopover() {
        if (!lifecycle().mounted() || !deleteConfirmPendingForActive()) {
            return;
        }
        if (deleteConfirmPopover != null) {
            deleteConfirmPopover.refreshTarget();
            return;
        }
        DeleteConfirmPopover next = new DeleteConfirmPopover();
        next.setClickGroup(deleteDatabaseButton);
        next.useEffect(
            FloatingEffect.create(deleteDatabaseButton, FloatingPlacement.bottomEnd, offset(3), flip(4), shift(4))
        );
        addRootWidget(scene().root(), next);
        deleteConfirmPopover = next;
    }

    private void scheduleCloseDeleteConfirmPopover() {
        if (deleteConfirmPopover == null || closeDeletePopoverScheduled) {
            return;
        }
        if (!lifecycle().mounted()) {
            closeDeleteConfirmPopoverNow();
            return;
        }
        closeDeletePopoverScheduled = true;
        scene().nextTick(() -> {
            closeDeletePopoverScheduled = false;
            if (!deleteConfirmPendingForActive()) {
                closeDeleteConfirmPopoverNow();
            }
        });
    }

    private void closeDeleteConfirmPopoverNow() {
        DeleteConfirmPopover active = deleteConfirmPopover;
        deleteConfirmPopover = null;
        closeDeletePopoverScheduled = false;
        if (active != null && active.parent() instanceof WidgetGroup<?> group) {
            group.remove(active);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addRootWidget(WidgetGroup<?> root, Widget widget) {
        ((WidgetGroup) root).addWidget(widget);
    }

    private final class DeleteConfirmPopover extends Widget implements OreUiTooltipProvider {

        private static final int pad = 7;
        private static final int btnH = 19;
        private static final int btnGap = 5;

        private int currentWidth = deleteConfirmPopupMinWidth;
        private Component targetName = Component.empty();
        private @Nullable Rect cancelRect;
        private @Nullable Rect confirmRect;

        DeleteConfirmPopover() {
            refreshTarget();
            useStyle(sizeOf(currentWidth, deleteConfirmPopupHeight), UIStyles.zIndex(320));
            onMouseClick((input, clickCount, context) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                FloatPos local = input.mouseRelative(this);
                int lx = (int) local.x();
                int ly = (int) local.y();
                if (confirmRect != null && confirmRect.contains(lx, ly)) {
                    CirrusUiSound.playClickSound();
                    confirmDeleteActiveDatabase();
                    context.consume();
                    return EventDispatch.consumed;
                }
                if (cancelRect != null && cancelRect.contains(lx, ly)) {
                    CirrusUiSound.playClickSound();
                    cancelDeleteActiveDatabase();
                    context.consume();
                    return EventDispatch.consumed;
                }
                context.consume();
                return EventDispatch.consumed;
            });
            onClickOutside(ctx -> cancelDeleteActiveDatabase());
            onKeyPressed((input, ctx) -> {
                if (input.isKey(GLFW.GLFW_KEY_ESCAPE)) {
                    cancelDeleteActiveDatabase();
                    ctx.consume();
                    return EventDispatch.consumed;
                }
                return EventDispatch.pass;
            });
        }

        void refreshTarget() {
            this.targetName = displayName(workspace.activeDatabase());
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            Component title = CirrusLangs.Calculator.Database.deleteConfirm.component();
            Component cancelLabel = CirrusLangs.Calculator.Database.deleteCancel.component();
            Component confirmLabel = CirrusLangs.Calculator.Database.deleteConfirm.component();

            int cancelW = DecisionIcons.measureButtonWidth(canvas, cancelLabel, 48, 8);
            int confirmW = DecisionIcons.measureButtonWidth(canvas, confirmLabel, 68, 8);
            int neededW = Math.max(
                deleteConfirmPopupMinWidth,
                Math.max(
                    pad * 2 + cancelW + btnGap + confirmW,
                    pad * 2 + canvas.font().width(title) + canvas.font().width(targetName) + 24
                )
            );
            if (neededW != currentWidth) {
                currentWidth = neededW;
                useStyle(sizeOf(currentWidth, deleteConfirmPopupHeight), UIStyles.zIndex(320));
            }
            int w = Math.max(currentWidth, width());
            int h = Math.max(deleteConfirmPopupHeight, height());

            OreUiPaint.popover(canvas, 0, 0, w, h, palette);
            canvas.strokeRect(1, 1, w - 2, h - 2, OreUiPaint.withAlpha(palette.ruleHardBan(), 0.72f), 1);

            int headerH = 22;
            OreUiPaint.headerBand(canvas, 1, 1, w - 2, headerH, palette, false);
            canvas.fill(1, 1, 2, headerH, palette.ruleHardBan());

            int badgeW = canvas.font().width(targetName) + 10;
            int badgeX = Math.max(pad + 44, w - pad - badgeW);
            OreUiPaint.tagPill(canvas, badgeX, 5, 13, targetName, palette.ruleHardBan(), palette);
            DecisionIcons.drawHorizontalMarqueeOrText(
                canvas,
                title,
                pad,
                ChromeText.centeredY(1, headerH, canvas),
                Math.max(24, badgeX - pad - 4),
                headerH,
                palette.textPrimary(),
                false
            );

            int btnY = h - pad - btnH;
            int avail = Math.max(40, w - pad * 2 - btnGap);
            int extra = Math.max(0, avail - cancelW - confirmW);
            int cW = cancelW + extra / 3;
            int dW = Math.max(confirmW, avail - cW);
            cancelRect = new Rect(pad, btnY, cW, btnH);
            confirmRect = new Rect(cancelRect.right() + btnGap, btnY, dW, btnH);

            DecisionIcons.drawActionButton(
                canvas,
                cancelRect,
                cancelLabel,
                DecisionIcons.ButtonTone.neutral,
                false,
                cancelRect.contains(mouseX, mouseY),
                false,
                palette
            );
            DecisionIcons.drawActionButton(
                canvas,
                confirmRect,
                confirmLabel,
                DecisionIcons.ButtonTone.danger,
                false,
                confirmRect.contains(mouseX, mouseY),
                false,
                palette
            );
        }

        @Override
        public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
            int lx = (int) localX;
            int ly = (int) localY;
            if (confirmRect != null && confirmRect.contains(lx, ly)) {
                return OreUiRichTooltip.builder(CirrusLangs.Calculator.Database.deleteConfirm.component())
                        .badge(targetName, OreUiRichTooltip.Tone.danger)
                        .text(CirrusLangs.Calculator.Database.deleteConfirmDesc.component(), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
            if (cancelRect != null && cancelRect.contains(lx, ly)) {
                return OreUiRichTooltip.builder(CirrusLangs.Calculator.Database.deleteCancel.component())
                        .text(CirrusLangs.Calculator.Database.deleteCancelDesc.component(), OreUiRichTooltip.Tone.secondary)
                        .build();
            }
            return null;
        }
    }

    public void setIndex(RecipeDatabaseIndex index) {
        this.index = Checks.checkNotNull(index, "index");
        searchBox.suggestionSource(new RecipeDatabaseSuggestionSource(index));
        applyQuery();
    }

    @Override
    public void tick() {
        super.tick();
        applyCompletedIndexBuild();
        applyCompletedQueryBuild();
        applyPendingScrollRestore();
    }

    public int debugVisibleResultCount() {
        return visibleResultCount;
    }

    public String debugQuery() {
        return searchBox.text();
    }

    public void debugSetQuery(String query) {
        searchBox.setText(query);
        applyQuery();
    }

    public void debugCompletePendingQuery() {
        CompletableFuture<QueryBuildResult> future = pendingQueryBuild;
        if (future == null) {
            return;
        }
        pendingQueryBuild = null;
        applyQueryResult(future.join());
    }

    public int debugResultCategoryCount() {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        return widget == null ? 0 : widget.debugCategoryCount();
    }

    public int debugResultCardCount() {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        return widget == null ? 0 : widget.debugCardCount();
    }

    public int debugResultSectionsContentHeight() {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        return widget == null ? 0 : widget.debugContentHeight();
    }

    public int debugSourceGroupsContentHeight() {
        VirtualizedSourceGroupsWidget widget = debugSourceGroupsWidget();
        return widget == null ? 0 : widget.debugContentHeight();
    }

    public int debugCollapsedResultCategoryCount() {
        return collapsedResultCategories.size();
    }

    public boolean debugResultCategoryCollapsed(int index) {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        return widget != null && widget.debugCategoryCollapsed(index);
    }

    public int debugResultCategoryY(int index) {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        return widget == null ? -1 : widget.debugCategoryY(index);
    }

    public void debugToggleResultCategory(int index) {
        VirtualizedResultSectionsWidget widget = debugResultSectionsWidget();
        if (widget != null) {
            widget.debugToggleCategory(index);
        }
    }

    private @Nullable VirtualizedResultSectionsWidget debugResultSectionsWidget() {
        for (Widget child : results.children()) {
            if (child instanceof VirtualizedResultSectionsWidget widget) {
                return widget;
            }
        }
        return null;
    }

    private @Nullable VirtualizedSourceGroupsWidget debugSourceGroupsWidget() {
        for (Widget child : results.children()) {
            if (child instanceof CirrusSectionWidget section) {
                for (Widget sectionChild : section.body().children()) {
                    if (sectionChild instanceof VirtualizedSourceGroupsWidget widget) {
                        return widget;
                    }
                }
            }
        }
        return null;
    }

    public int debugSearchSuggestionCount() {
        return searchBox.debugSuggestionCount();
    }

    public String debugViewMode() {
        return viewMode.name();
    }

    public String debugSortMode() {
        return sortMode.name();
    }

    public String debugSortDirection() {
        return sortDirection.name();
    }

    public String debugActiveDatabaseId() {
        return activeDatabaseId;
    }

    public int debugCustomDatabaseCount() {
        return workspace.customDatabases().size();
    }

    public int debugActiveDatabaseRecipeCount() {
        return workspace.activeDatabase().recipes().size();
    }

    public int debugIndexRecordCount() {
        return index.records().size();
    }

    public int debugSystemCatalogRecordCount() {
        return systemCatalogIndex.records().size();
    }

    public boolean debugDatabaseScopedIndex() {
        return databaseScopedIndex;
    }

    public boolean debugActiveDatabaseBuiltin() {
        return workspace.activeDatabase().builtin();
    }

    public boolean debugActiveDatabaseEditable() {
        return activeDatabaseEditable();
    }

    public boolean debugBrowserToolbarVisible() {
        return toolbar.visible();
    }

    public boolean debugSearchBoxVisible() {
        return searchBox.visible();
    }

    public boolean debugDatabaseChoiceVisible() {
        return databaseChoice.visible();
    }

    public boolean debugCreateDatabaseButtonVisible() {
        return createDatabaseButton.visible();
    }

    public boolean debugDeleteDatabaseConfirmVisible() {
        return deleteConfirmPendingForActive();
    }

    public boolean debugDeleteDatabaseEnabled() {
        return deleteDatabaseButton.enabled();
    }

    public boolean debugDeleteDatabaseVisible() {
        return deleteDatabaseButton.visible();
    }

    public boolean debugSourcesButtonEnabled() {
        return sourcesButton.enabled();
    }

    public boolean debugSourcesButtonVisible() {
        return sourcesButton.visible();
    }

    public boolean debugViewButtonVisible() {
        return viewButton.visible();
    }

    public boolean debugSortButtonVisible() {
        return sortButton.visible();
    }

    public boolean debugSortDirectionButtonVisible() {
        return sortDirectionButton.visible();
    }

    public int debugSystemRecipeSelectionCount() {
        return visibleSystemRecipeSelectionCount;
    }

    public boolean debugRecipeDetailOpen() {
        return selectedRecipeDetail != null;
    }

    public int debugRecipeDetailEffectCount() {
        return visibleRecipeDetailEffectCount;
    }

    public int debugRecipeDetailPluginCount() {
        return visibleRecipeDetailPluginCount;
    }

    public int debugRecipeDetailSectionCount() {
        return visibleRecipeDetailSectionCount;
    }

    public boolean debugRecipeDetailUsesJeiPreview() {
        return visibleRecipeDetailJeiPreview;
    }

    public boolean debugProjectionEffectsMerged() {
        return projectionEffectsMerged;
    }

    public void debugSetProjectionEffectsMerged(boolean merged) {
        setProjectionEffectsMerged(merged);
    }

    public boolean debugProjectionDiffShowAll() {
        return projectionDiffShowAll;
    }

    public void debugSetProjectionDiffShowAll(boolean showAll) {
        if (projectionDiffShowAll == showAll) {
            return;
        }
        projectionDiffShowAll = showAll;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    public @Nullable String debugSelectedRecipeDetail() {
        return selectedRecipeDetail == null ? null : recipeLabel(selectedRecipeDetail);
    }

    public @Nullable String debugSelectedProjectionPlugin() {
        return selectedProjectionPluginId == null ? null : selectedProjectionPluginId.toString();
    }

    public void debugSelectProjectionPlugin(String pluginId) {
        Namespace id = parseNamespace(pluginId);
        if (id != null) {
            selectProjectionPlugin(id);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void debugSetProjectionContextOption(String optionId, Object value) {
        Namespace id = parseNamespace(optionId);
        if (id == null) {
            return;
        }
        for (ProjectionContextOption option : projectionContextOptions) {
            if (option.id().equals(id)) {
                setProjectionContextValue(option, value);
                return;
            }
        }
    }

    public @Nullable String debugSelectedSystemRecipeSource() {
        return selectedSystemRecipeSource == null ? null : selectedSystemRecipeSource.toString();
    }

    public int debugActiveDatabaseSystemSourceCount() {
        return workspace.activeDatabase().sources().size();
    }

    public int debugEnabledDatabaseSystemSourceCount() {
        return workspace.activeDatabase().enabledSources().size();
    }

    public void debugToggleSystemSource(String sourceId) {
        Namespace source = parseNamespace(sourceId);
        if (source != null) {
            toggleSystemSource(source);
        }
    }

    public void debugSetSystemSourceEnabled(String sourceId, boolean enabled) {
        Namespace source = parseNamespace(sourceId);
        if (source != null) {
            setSystemSourceEnabled(source, enabled);
        }
    }

    public void debugSetSystemRecipeSelected(String sourceId, String recipeId, boolean selected) {
        DatabaseRecipeRef ref = parseRecipeRef(sourceId, recipeId);
        if (ref != null) {
            setRecipeSelected(ref, selected);
        }
    }

    public void debugSetVisibleSystemRecipesSelected(String sourceId, boolean selected) {
        Namespace source = parseNamespace(sourceId);
        if (source == null) {
            return;
        }
        try {
            setRecipeSelectionsSelected(systemRecipeSelections(source), selected);
        } catch (SearchParseException ignored) {}
    }

    public void debugOpenSystemRecipeSource(String sourceId) {
        Namespace source = parseNamespace(sourceId);
        if (source != null) {
            openSystemRecipeSource(source);
        }
    }

    public void debugLeaveSystemRecipeSource() {
        leaveSystemRecipeSource();
    }

    public void debugOpenSourcesPage() {
        openSourcesPage();
    }

    public void debugLeaveSourcesPage() {
        leaveSourcesPage();
    }

    public boolean debugSourcesPageOpen() {
        return sourcesPageOpen;
    }

    public void debugOpenFirstResultDetail() {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            if (!matches.isEmpty()) {
                openRecipeDetail(matches.getFirst().record());
            }
        } catch (SearchParseException ignored) {}
    }

    public void debugLeaveRecipeDetail() {
        closeRecipeDetail();
    }

    public void debugRefreshProjectionPreservingScroll() {
        preserveScrollOnNextApply = true;
        applyQuery();
    }

    public boolean debugActiveDatabaseContainsRecipe(String sourceId, String recipeId) {
        DatabaseRecipeRef ref = parseRecipeRef(sourceId, recipeId);
        return ref != null && workspace.activeDatabase().contains(ref);
    }

    public void debugSetActiveDatabase(String databaseId) {
        setActiveDatabase(databaseId);
    }

    public RecipeDetailOrigin detailOrigin() {
        return detailOrigin;
    }

    public void exitPlannerProjectionIfActive() {
        if (detailOrigin == RecipeDetailOrigin.plannerProjection && selectedRecipeDetail != null) {
            leaveRecipeDetail();
        }
    }

    public void debugCloseRecipeDetail() {
        closeRecipeDetail();
    }

    public boolean openRecipe(RecipeEntry<?> recipe) {
        return openRecipe(recipe, null, RecipeDetailOrigin.databaseList, null);
    }

    public boolean openRecipe(RecipeEntry<?> recipe, @Nullable Runnable onBack) {
        return openRecipe(recipe, null, onBack != null ? RecipeDetailOrigin.plannerProjection : RecipeDetailOrigin.databaseList, onBack);
    }

    public boolean openProjectionPipeline(
        @Nullable RecipeEntry<?> recipe,
        @Nullable CompiledRecipeKey recipeKey,
        @Nullable Runnable onBackToPlanner
    ) {
        if (recipe == null && recipeKey == null) {
            return false;
        }
        if (openRecipe(recipe, recipeKey, RecipeDetailOrigin.plannerProjection, onBackToPlanner)) {
            return true;
        }
        pendingOpenRecipe = recipe;
        pendingOpenRecipeKey = recipeKey;
        pendingOpenRecipeOrigin = RecipeDetailOrigin.plannerProjection;
        pendingOpenRecipeBackAction = onBackToPlanner;
        if (pendingIndexBuild == null && databaseScopedIndex) {
            startIndexBuild(true);
        }
        return false;
    }

    private boolean openRecipe(
        @Nullable RecipeEntry<?> recipe,
        @Nullable CompiledRecipeKey recipeKey,
        RecipeDetailOrigin origin,
        @Nullable Runnable onBack
    ) {
        RecipeDatabaseRecord record = findRecipeRecord(index, recipe, recipeKey);
        if (record == null) {
            record = findRecipeRecord(systemCatalogIndex, recipe, recipeKey);
        }
        if (record == null && recipe == null && recipeKey != null && recipeKey.explicitRecipeId().isPresent()) {
            RecipeEntry<?> resolved = resolveRecipeKeyEntry(recipeKey);
            if (resolved != null) {
                recipe = resolved;
                record = findRecipeRecord(index, resolved, recipeKey);
                if (record == null) {
                    record = findRecipeRecord(systemCatalogIndex, resolved, recipeKey);
                }
            }
        }
        if (record == null && recipe != null) {
            List<RecipeDatabaseRecord> direct = calculatorProjectionIndex(recipe).records();
            if (!direct.isEmpty()) {
                record = direct.getFirst();
            }
        }
        if (record == null) {
            return false;
        }
        pendingOpenRecipe = null;
        pendingOpenRecipeKey = null;
        pendingOpenRecipeBackAction = null;
        pendingOpenRecipeOrigin = RecipeDetailOrigin.databaseList;
        openRecipeDetail(record, false, origin, onBack);
        return true;
    }

    public boolean openRecipeOrDefer(@Nullable RecipeEntry<?> recipe) {
        return openRecipeOrDefer(recipe, null);
    }

    public boolean openRecipeOrDefer(@Nullable RecipeEntry<?> recipe, @Nullable Runnable onBack) {
        if (recipe == null) {
            return false;
        }
        RecipeDetailOrigin origin = onBack != null ? RecipeDetailOrigin.plannerProjection : RecipeDetailOrigin.databaseList;
        if (openRecipe(recipe, null, origin, onBack)) {
            return true;
        }
        pendingOpenRecipe = recipe;
        pendingOpenRecipeKey = null;
        pendingOpenRecipeOrigin = origin;
        pendingOpenRecipeBackAction = onBack;
        if (pendingIndexBuild == null && databaseScopedIndex) {
            startIndexBuild(true);
        }
        return false;
    }

    public ProjectionContextScope debugProjectionContextScope() {
        return projectionContext().get(ProjectionContextKeys.scope);
    }

    public String debugProjectionContextDatabaseId() {
        return projectionContext().get(ProjectionContextKeys.database).databaseId();
    }

    public boolean debugProjectionContextHasCalculatorRecipe() {
        return projectionContext().get(ProjectionContextKeys.calculator).hasRecipe();
    }

    public void debugRequestDeleteActiveDatabase() {
        requestDeleteActiveDatabase();
    }

    public void debugConfirmDeleteActiveDatabase() {
        confirmDeleteActiveDatabase();
    }

    public boolean debugCreateDatabaseEditorOpen() {
        return createDatabaseEditorOpen;
    }

    public String debugCreateDatabaseName() {
        return createDatabaseNameField.text();
    }

    public boolean debugCreateDatabaseConfirmEnabled() {
        return confirmCreateDatabaseButton.enabled();
    }

    public void debugOpenCreateDatabaseEditor() {
        setCreateDatabaseEditorOpen(true);
    }

    public void debugCloseCreateDatabaseEditor() {
        setCreateDatabaseEditorOpen(false);
    }

    public void debugSetCreateDatabaseName(String name) {
        createDatabaseNameField.setText(name);
        updateCreateDatabaseConfirmState();
    }

    public void debugConfirmCreateDatabaseName() {
        confirmCreateDatabase();
    }

    public void debugSetViewMode(String mode) {
        viewMode = ViewMode.valueOf(mode);
        syncControls();
        applyQuery();
    }

    public void debugSetSortMode(String mode) {
        sortMode = SortMode.valueOf(mode);
        syncControls();
        applyQuery();
    }

    public void debugSetSortDirection(String direction) {
        sortDirection = SortDirection.valueOf(direction);
        syncControls();
        applyQuery();
    }

    public List<String> debugViewTooltipLines() {
        return debugTooltipLines(viewTooltip());
    }

    public Tooltip debugViewTooltip() {
        return viewTooltip();
    }

    public Tooltip debugFirstResultTooltip() {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            if (matches.isEmpty()) {
                return Tooltip.create();
            }
            return recipeTooltip(matches.getFirst().record());
        } catch (SearchParseException ignored) {
            return Tooltip.create();
        }
    }

    public Tooltip debugFirstResultActionTooltip(String action) {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            if (matches.isEmpty()) {
                return Tooltip.create();
            }
            return recipeActionTooltip(matches.getFirst().record(), ResultCardAction.valueOf(action));
        } catch (IllegalArgumentException ignored) {
            return Tooltip.create();
        }
    }

    public void debugActivateFirstResultCard(String action) {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            if (!matches.isEmpty()) {
                activateRecipeCard(matches.getFirst().record(), ResultCardAction.valueOf(action), false);
            }
        } catch (SearchParseException ignored) {}
    }

    public void debugOpenFirstResultCardDefault() {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            if (!matches.isEmpty()) {
                openRecipeDetail(matches.getFirst().record(), false);
            }
        } catch (SearchParseException ignored) {}
    }

    public @Nullable String debugFirstResultSystemGroup() {
        try {
            List<RecipeDatabaseResult> matches = sort(index.search(searchBox.text()));
            return matches.isEmpty() ? null : systemGroupKey(matches.getFirst().record());
        } catch (SearchParseException ignored) {
            return null;
        }
    }

    public List<String> debugSortTooltipLines() {
        return debugTooltipLines(sortTooltip());
    }

    public Tooltip debugSortTooltip() {
        return sortTooltip();
    }

    public List<String> debugCreateDatabaseTooltipLines() {
        return debugTooltipLines(createDatabaseTooltip());
    }

    public List<String> debugDatabaseChoiceTooltipLines() {
        return debugTooltipLines(databaseChoiceTooltip());
    }

    public static List<String> debugTooltipLines(Tooltip tooltip) {
        ArrayList<String> lines = new ArrayList<>();
        for (TooltipEntry entry : tooltip.flatEntries()) {
            switch (entry) {
                case TooltipEntry.TextEntry text -> lines.add(text.text().getString());
                case TooltipEntry.DynamicEntry dynamic -> lines.add(dynamic.provider().get().getString());
                case TooltipEntry.ComponentEntry ignored -> {}
                case TooltipEntry.RichTextEntry rich -> lines.add(rich.text().toComponent().getString());
            }
        }
        return List.copyOf(lines);
    }

    public String debugSortTooltipModeState() {
        return sortMode.name() + "->" + nextSortMode().name();
    }

    public String debugViewTooltipModeState() {
        return viewMode.name() + "->" + nextViewMode().name();
    }

    public static int viewModeButtonWidth() {
        return viewButtonWidth;
    }

    public static int viewModeButtonHeight() {
        return viewButtonHeight;
    }

    public static int databaseChoiceWidth() {
        return databaseChoiceWidth;
    }

    public static int createDatabaseButtonWidth() {
        return createDatabaseButtonWidth;
    }

    public static int createDatabaseButtonHeight() {
        return createDatabaseButtonHeight;
    }

    public static int deleteDatabaseButtonWidth() {
        return deleteDatabaseButtonWidth;
    }

    public static int deleteDatabaseButtonHeight() {
        return deleteDatabaseButtonHeight;
    }

    public static int createDatabaseEditorWidth() {
        return createDatabaseEditorWidth;
    }

    public static int createDatabaseNameFieldMinWidth() {
        return createDatabaseNameFieldMinWidth;
    }

    public static int sortModeButtonWidth() {
        return sortButtonWidth;
    }

    public static int sortModeButtonHeight() {
        return sortButtonHeight;
    }

    public static int sortDirectionButtonWidth() {
        return sortDirectionButtonWidth;
    }

    public static int sortDirectionButtonHeight() {
        return sortDirectionButtonHeight;
    }

    public static int sourcesButtonWidth() {
        return sourcesButtonWidth;
    }

    public static int sourcesButtonHeight() {
        return sourcesButtonHeight;
    }

    public static int sectionHeaderHeight() {
        return sectionHeaderHeight;
    }

    public static int sectionHeaderPaddingLeft() {
        return sectionHeaderPaddingLeft;
    }

    public static int sectionHeaderPaddingRight() {
        return sectionHeaderPaddingRight;
    }

    public static int sourceSectionBodyPadding() {
        return sourceSectionBodyPadding;
    }

    public static int resultSectionBodyPadding() {
        return resultSectionBodyPadding;
    }

    public static int resultCategoryHeaderHeight() {
        return resultCategoryHeaderHeight;
    }

    public static int resultCategoryGroupPadding() {
        return resultCategoryGroupPadding;
    }

    public static int resultCategoryHeaderPaddingLeft() {
        return resultCategoryHeaderPaddingLeft;
    }

    public static int resultCategoryHeaderPaddingRight() {
        return resultCategoryHeaderPaddingRight;
    }

    public static int resultCategoryCountWidth() {
        return resultCategoryCountWidth;
    }

    public static int resultCategoryCountHeight() {
        return resultCategoryCountHeight;
    }

    public static int resultCategoryCountPadding() {
        return resultCategoryCountPadding;
    }

    public static int systemSourceRowMinWidth() {
        return systemSourceRowMinWidth;
    }

    public static int systemSourceRowMaxWidth() {
        return systemSourceRowMaxWidth;
    }

    public static int systemSourceControlHeight() {
        return systemSourceControlHeight;
    }

    public static int systemSourceControlGap() {
        return systemSourceControlGap;
    }

    public static int systemSourceLabelPaddingLeft() {
        return systemSourceLabelPaddingLeft;
    }

    public static int systemSourceLabelPaddingRight() {
        return systemSourceLabelPaddingRight;
    }

    public static int gridCardPreferredWidth() {
        return gridCardPreferredWidth;
    }

    public static int gridCardMinWidth() {
        return gridCardMinWidth;
    }

    public static int gridCardHeight() {
        return gridCardHeight;
    }

    public static int gridGap() {
        return gridGap;
    }

    public static float gridCardBasisPercent() {
        return gridCardBasisPercent;
    }

    public static int gridBatchColumns() {
        return gridBatchColumns;
    }

    public static int listRowHeight() {
        return listRowHeight;
    }

    public static int listRowGap() {
        return listRowGap;
    }

    public static int listRowHorizontalPadding() {
        return listRowHorizontalPadding;
    }

    public static int listOutputSlotLimit() {
        return listOutputSlotLimit;
    }

    public static int listOutputStripWidth(int count) {
        return RecipeContentSlotsWidget.stripWidth(count, listOutputSlotLimit, listOutputSlotGap);
    }

    public static int resultCardActionButtonSize() {
        return resultCardActionButtonSize;
    }

    public static int resultCardActionColumnWidth() {
        return resultCardActionColumnWidth;
    }

    public static int detailIconButtonSize() {
        return detailIconButtonSize;
    }

    public static int detailEffectRowHeight() {
        return detailEffectRowHeight;
    }

    public static int detailProjectionControlPanelWidth() {
        return detailProjectionControlPanelWidth;
    }

    public static int detailProjectionControlPanelHeight() {
        return detailProjectionControlPanelHeight;
    }

    public static int detailProjectionRowPadding() {
        return detailProjectionRowPadding;
    }

    public static int detailProjectionPanelGap() {
        return detailProjectionPanelGap;
    }

    public static int detailProjectionControlMarginLeft() {
        return detailProjectionControlMarginLeft;
    }

    public static int systemRecipeSelectionRowHeight() {
        return systemRecipeSelectionRowHeight;
    }

    public static int systemRecipeSelectionRowGap() {
        return systemRecipeSelectionRowGap;
    }

    public static int systemRecipeSelectionRowPadding() {
        return systemRecipeSelectionRowPadding;
    }

    public static int systemSourceGroupHeaderHeight() {
        return systemSourceGroupHeaderHeight;
    }

    public static int systemSourceGroupPadding() {
        return systemSourceGroupPadding;
    }

    public static int debugSystemSourceRowWidth(String sourceId) {
        return systemSourceRowWidth(Namespace.parse(sourceId));
    }

    public static int systemRecipeSelectionActionGap() {
        return systemRecipeSelectionActionGap;
    }

    public static int systemRecipeActionButtonWidth() {
        return systemRecipeActionButtonWidth;
    }

    public static int systemRecipeSelectionListHeight(int count) {
        if (count <= 0) {
            return 0;
        }
        return count * systemRecipeSelectionRowHeight + Math.max(0, count - 1) * systemRecipeSelectionRowGap;
    }

    private void applyQuery() {
        queryScheduleToken++;
        applyQueryScheduled = false;
        if (lifecycle().unmounted()) {
            refreshOnRemount = true;
            return;
        }
        boolean preserveScroll = preserveScrollOnNextApply && selectedRecipeDetail != null;
        String targetScrollKey = scrollPositionKey();
        ScrollSnapshot scrollToRestore = preserveScroll
                ? currentScrollSnapshot()
                : restoreSavedScrollOnNextApply ? savedScrollPositions.get(targetScrollKey) : null;
        preserveScrollOnNextApply = false;
        restoreSavedScrollOnNextApply = false;
        long requestId = ++queryRequestId;
        clearPendingScrollRestore();
        clearResults();
        resetScroll();
        results.useStyle(selectedRecipeDetail != null ? alignItemsCenter() : alignItemsStretch());
        if (selectedRecipeDetail != null) {
            addRecipeDetailPage(selectedRecipeDetail);
            restoreScroll(scrollToRestore);
            return;
        }
        if (selectedSystemRecipeSource != null) {
            addSystemRecipeSourcePage(selectedSystemRecipeSource);
            restoreScroll(scrollToRestore);
            return;
        }
        if (sourcesPageOpen) {
            addSourceOverviewPage();
            restoreScroll(scrollToRestore);
            return;
        }
        if (shouldBuildQueryAsync()) {
            startQueryBuild(requestId, scrollToRestore);
            return;
        }
        QueryBuildResult queryResult = buildQueryResult(
            requestId,
            index,
            searchBox.text(),
            sortMode,
            sortDirection,
            activeCategoryFilter,
            quickFeatureFilter,
            contentFocus,
            contentFocusRole,
            scrollToRestore
        );
        applyQueryResult(queryResult);
    }

    private boolean shouldBuildQueryAsync() {
        return lifecycle().mounted();
    }

    private void startQueryBuild(long requestId, @Nullable ScrollSnapshot scrollToRestore) {
        RecipeDatabaseIndex indexSnapshot = index;
        String querySnapshot = searchBox.text();
        SortMode sortModeSnapshot = sortMode;
        SortDirection sortDirectionSnapshot = sortDirection;
        String categorySnapshot = activeCategoryFilter;
        QuickFeatureFilter featureSnapshot = quickFeatureFilter;
        TargetDemand contentFocusSnapshot = contentFocus;
        ContentFocusRole contentRoleSnapshot = contentFocusRole;
        pendingQueryBuild = CirrusUiAsync.recipeTask(
            () -> buildQueryResult(
                requestId,
                indexSnapshot,
                querySnapshot,
                sortModeSnapshot,
                sortDirectionSnapshot,
                categorySnapshot,
                featureSnapshot,
                contentFocusSnapshot,
                contentRoleSnapshot,
                scrollToRestore
            )
        );
        if (shouldShowIndexProgress()) {
            showIndexProgressStatus();
        }
    }

    private static QueryBuildResult buildQueryResult(
        long requestId,
        RecipeDatabaseIndex index,
        String query,
        SortMode sortMode,
        SortDirection sortDirection,
        @Nullable String categoryFilter,
        QuickFeatureFilter featureFilter,
        @Nullable TargetDemand focusFilter,
        ContentFocusRole focusRole,
        @Nullable ScrollSnapshot scrollToRestore
    ) {
        if (shouldWaitForMoreSearchInput(query)) {
            return QueryBuildResult.results(requestId, query, sortMode, sortDirection, 0, List.of(), scrollToRestore);
        }
        try {
            // Push category filter into RecipeDatabaseIndex posting intersections and skip
            // engine-side sorting since DatabasePage.sort applies the active UI sort order.
            List<RecipeDatabaseResult> raw = index.searchForDisplay(query, categoryFilter, false);
            List<RecipeDatabaseResult> filtered;
            if ((featureFilter == null || featureFilter == QuickFeatureFilter.all) && focusFilter == null) {
                filtered = raw;
            } else {
                filtered = new ArrayList<>(raw.size());
                for (RecipeDatabaseResult item : raw) {
                    if (matchesFeatureFilter(item.record(), featureFilter)
                            && matchesContentFocus(item.record(), focusFilter, focusRole)) {
                        filtered.add(item);
                    }
                }
            }
            List<RecipeDatabaseResult> matches = sort(filtered, sortMode, sortDirection);
            return QueryBuildResult.results(
                requestId,
                query,
                sortMode,
                sortDirection,
                matches.size(),
                buildResultBuckets(matches, sortMode),
                scrollToRestore
            );
        } catch (SearchParseException ex) {
            return QueryBuildResult.invalid(requestId, query, sortMode, sortDirection, scrollToRestore);
        }
    }

    private static boolean shouldWaitForMoreSearchInput(String query) {
        if (query == null || query.isBlank() || !query.equals(query.stripTrailing())) {
            return false;
        }
        String token = trailingSearchToken(query);
        if (token.isBlank()) {
            return false;
        }
        if (isPrefixOnlySearchToken(token)) {
            return true;
        }
        if (token.equals("!") || token.equals("-") || token.equals("(")) {
            return true;
        }
        String body = token.startsWith("!") || token.startsWith("-") ? token.substring(1) : token;
        if (body.isBlank()) {
            return true;
        }
        SearchField prefixField = body.length() == 1 ? CirrusSearchFields.set.byJeiPrefix(body.charAt(0)) : null;
        if (prefixField != null) {
            return true;
        }
        if (CirrusSearchFields.set.isKnownAlias(body) && query.charAt(query.length() - 1) != ' ') {
            return true;
        }
        int colon = body.indexOf(':');
        if (colon > 0 && colon == body.length() - 1 && CirrusSearchFields.set.isKnownAlias(body.substring(0, colon))) {
            return true;
        }
        if (colon > 0 && CirrusSearchFields.set.isKnownAlias(body.substring(0, colon))) {
            String value = body.substring(colon + 1);
            if (shouldWaitForSearchValue(value)) {
                return true;
            }
        } else if (shouldWaitForPlainSearchToken(body)) {
            return true;
        }
        if (body.endsWith(".") && hasKnownFieldAliasPrefix(body)) {
            return true;
        }
        return incompleteAmountModifier(body);
    }

    private static boolean isPrefixOnlySearchToken(String token) {
        String body = token.startsWith("!") || token.startsWith("-") ? token.substring(1) : token;
        if (body.isBlank()) {
            return true;
        }
        if (body.length() == 1 && CirrusSearchFields.set.byJeiPrefix(body.charAt(0)) != null) {
            return true;
        }
        return switch (body) {
            case "@", "$", "#", "&", "%", "in:", "out:", "cat:", "byproduct:", "bp:", "by:", "name:", "id:", "mod:",
                    "system:", "db:", "machine:" ->
                true;
            default -> false;
        };
    }

    private static boolean shouldWaitForPlainSearchToken(String body) {
        if (body.isBlank() || body.equals("*") || incompleteAmountModifier(body)) {
            return true;
        }
        if (body.indexOf(':') >= 0 || body.indexOf('*') >= 0 || body.indexOf('?') >= 0) {
            return false;
        }
        return meaningfulSearchChars(body) < 2;
    }

    private static boolean shouldWaitForSearchValue(String value) {
        if (value.isBlank() || value.equals("*") || incompleteAmountModifier(value)) {
            return true;
        }
        if (value.indexOf('*') >= 0 || value.indexOf('?') >= 0) {
            return false;
        }
        return meaningfulSearchChars(value) < 2;
    }

    private static int meaningfulSearchChars(String value) {
        int count = 0;
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (Character.isLetterOrDigit(c)) {
                count++;
            }
        }
        return count;
    }

    private static String trailingSearchToken(String query) {
        int end = query.length();
        while (end > 0 && Character.isWhitespace(query.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && !Character.isWhitespace(query.charAt(start - 1)) && query.charAt(start - 1) != '(') {
            start--;
        }
        return query.substring(start, end);
    }

    private static boolean hasKnownFieldAliasPrefix(String value) {
        for (String prefix : List
                .of("in.", "out.", "cat.", "byproduct.", "bp.", "by.", "ingredient.", "result.", "results.")) {
            if (value.equals(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean incompleteAmountModifier(String body) {
        if (!body.startsWith("*")) {
            return false;
        }
        String suffix = body.substring(1).trim();
        return suffix.isEmpty()
                || suffix.equals(">")
                || suffix.equals("<")
                || suffix.equals("=")
                || suffix.equals(">=")
                || suffix.equals("<=");
    }

    private void applyCompletedQueryBuild() {
        CompletableFuture<QueryBuildResult> future = pendingQueryBuild;
        if (future == null || !future.isDone()) {
            return;
        }
        pendingQueryBuild = null;
        QueryBuildResult result;
        try {
            result = future.join();
        } catch (CompletionException ignored) {
            return;
        }
        applyQueryResult(result);
    }

    private List<String> matchNeedles = List.of();
    private int matchNeedlesVersion;

    /** Positive text needles of the current query, used to highlight matches in result labels. */
    private static List<String> extractMatchNeedles(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        SearchExpression expression;
        try {
            expression = CirrusSearchFields.parser().parse(query);
        } catch (RuntimeException ignored) {
            return List.of();
        }
        LinkedHashSet<String> needles = new LinkedHashSet<>();
        collectMatchNeedles(expression, needles);
        return List.copyOf(needles);
    }

    private static void collectMatchNeedles(SearchExpression expression, LinkedHashSet<String> needles) {
        switch (expression) {
            case SearchExpression.Term term -> {
                SearchTerm search = term.term();
                if (search.operator() != SearchOperator.contains && search.operator() != SearchOperator.exact) {
                    return;
                }
                SearchField field = search.field();
                if (field.numeric()
                        || field == CirrusSearchFields.mod
                        || field == CirrusSearchFields.system
                        || field == CirrusSearchFields.db
                        || field == CirrusSearchFields.profile
                        || field == CirrusSearchFields.plan) {
                    return;
                }
                String value = search.value();
                if (!value.isBlank() && value.indexOf('*') < 0 && value.indexOf('?') < 0) {
                    needles.add(value.toLowerCase(Locale.ROOT));
                }
            }
            case SearchExpression.And and -> {
                for (SearchExpression child : and.terms()) {
                    collectMatchNeedles(child, needles);
                }
            }
            case SearchExpression.Or or -> {
                for (SearchExpression child : or.terms()) {
                    collectMatchNeedles(child, needles);
                }
            }
            default -> {}
        }
    }

    private void applyQueryResult(QueryBuildResult result) {
        applyQueryResult(result, true);
    }

    private void applyQueryResult(QueryBuildResult result, boolean resetScrollPosition) {
        if (lifecycle().unmounted()) {
            refreshOnRemount = true;
            return;
        }
        if (result.requestId() != queryRequestId
                || selectedRecipeDetail != null
                || selectedSystemRecipeSource != null
                || sourcesPageOpen
                || !result.query().equals(searchBox.text())
                || result.sortMode() != sortMode
                || result.sortDirection() != sortDirection) {
            return;
        }
        clearPendingScrollRestore();
        clearResults();
        lastAppliedResult = null;
        matchNeedles = result.invalidQuery() ? List.of() : extractMatchNeedles(result.query());
        matchNeedlesVersion++;
        if (resetScrollPosition) {
            resetScroll();
        }
        if (result.invalidQuery()) {
            addStatus(CirrusLangs.Calculator.Database.invalidQuery.component(), CirrusPalette::ruleHardBan);
            visibleResultCount = 0;
            visibleSystemRecipeSelectionCount = 0;
            visibleRecipeDetailEffectCount = 0;
            visibleRecipeDetailPluginCount = 0;
            visibleRecipeDetailSectionCount = 0;
            restoreScroll(result.scrollToRestore());
            return;
        }
        visibleSystemRecipeSelectionCount = 0;
        visibleRecipeDetailEffectCount = 0;
        visibleRecipeDetailPluginCount = 0;
        visibleRecipeDetailSectionCount = 0;
        visibleResultCount = result.visibleResultCount();
        if (result.visibleResultCount() == 0) {
            addStatus(CirrusLangs.Calculator.Database.empty.component(), CirrusPalette::textMuted);
            restoreScroll(result.scrollToRestore());
            return;
        }
        addResultBuckets(result.buckets());
        lastAppliedResult = result;
        restoreScroll(result.scrollToRestore());
        notifyExplorerListeners();
    }

    private void rememberScrollPosition() {
        settlePageScrollForInteraction();
        savedScrollPositions.put(scrollPositionKey(), currentScrollSnapshot());
    }

    private ScrollSnapshot currentScrollSnapshot() {
        return new ScrollSnapshot(scrollState().targetScrollX(), scrollState().targetScrollY());
    }

    private void requestApplyQueryWithSavedScroll() {
        restoreSavedScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void restoreScroll(@Nullable ScrollSnapshot scroll) {
        if (scroll != null) {
            pendingScrollRestore = scroll;
            pendingScrollRestoreTicks = 8;
            applyPendingScrollRestore();
        }
    }

    private void applyPendingScrollRestore() {
        ScrollSnapshot scroll = pendingScrollRestore;
        if (scroll == null) {
            return;
        }
        scrollState().jumpTo(scroll.x(), scroll.y());
        viewport().setContentOffset(scrollState().scrollX(), scrollState().scrollY());
        boolean restored = Math.abs(scrollState().targetScrollX() - scroll.x()) < 0.5f
                && Math.abs(scrollState().targetScrollY() - scroll.y()) < 0.5f;
        if (restored || --pendingScrollRestoreTicks <= 0) {
            pendingScrollRestore = null;
            pendingScrollRestoreTicks = 0;
        }
    }

    private void clearPendingScrollRestore() {
        pendingScrollRestore = null;
        pendingScrollRestoreTicks = 0;
    }

    private void settlePageScrollForInteraction() {
        if (!scrollState().isAnimating()) {
            return;
        }
        float x = scrollState().scrollX();
        float y = scrollState().scrollY();
        scrollState().jumpTo(x, y);
        viewport().setContentOffset(x, y);
    }

    private String scrollPositionKey() {
        if (selectedRecipeDetail != null) {
            return "detail:" + activeDatabaseId + ":" + recipeScrollKey(selectedRecipeDetail);
        }
        if (selectedSystemRecipeSource != null) {
            return "source-recipes:" + activeDatabaseId + ":" + selectedSystemRecipeSource;
        }
        if (sourcesPageOpen) {
            return "sources:" + activeDatabaseId;
        }
        return "results:" + activeDatabaseId + ":" + viewMode + ":" + sortMode + ":" + sortDirection + ":"
                + searchBox.text();
    }

    private static String recipeScrollKey(RecipeDatabaseRecord record) {
        ResourceLocation id = record.recipe().id();
        return record.recipe().systemId() + ":"
                + (id == null ? Integer.toHexString(record.recipe().hashCode()) : id.toString());
    }

    private CirrusSectionWidget resultSection(Component title) {
        CirrusSectionWidget section = new CirrusSectionWidget(title).chrome(CirrusSectionWidget.Chrome.outlinedFlat);
        styleSectionHeader(section);
        return section;
    }

    private void styleSectionHeader(CirrusSectionWidget section) {
        section.titleWidget().textPadding(sectionHeaderPaddingLeft, sectionHeaderPaddingRight);
        section.titleWidget().useStyle(widthOf(TaffyDimension.percent(1f)), heightOf(sectionHeaderHeight), minWidth(0));
        bindThemedSurface(section.titleWidget(), "cirrus-input", CirrusThemeTextures::recessed);
    }

    private void bindThemedSurface(
        Widget target,
        @Nullable String styleClass,
        Function<CirrusThemeTextures, VisualTexture> selector
    ) {
        if (styleClass != null) {
            target.addStyleClass(styleClass);
        }
        Runnable apply = () -> target
                .defaultStyle(UIStyle.of(background(selector.apply(CirrusUiTheme.textures(this)))));
        apply.run();
        target.onMount((scene, context, handle) -> CirrusUiTheme.bindThemeListener(target, handle, apply));
    }

    private void addRecipeDetailPage(RecipeDatabaseRecord record) {
        visibleResultCount = 0;
        visibleSystemRecipeSelectionCount = 0;
        ProjectionResult result = projectionResult(record.projection());
        visibleRecipeDetailEffectCount = result == null ? 0 : result.allChanges().size();
        visibleProjectionOptionsByPlugin = relevantProjectionOptionsByPlugin(record.projection(), result);
        List<ProjectionPlugin> detailPlugins = relevantProjectionPlugins(record.projection(), result);
        visibleRecipeDetailPluginCount = detailPlugins.size();
        visibleRecipeDetailSectionCount = 0;
        visibleRecipeDetailJeiPreview = false;

        ensureSelectedProjectionPlugin(record.projection(), result, detailPlugins);
        WidgetGroup<Widget> shell = new WidgetGroup<>();
        shell.useStyle(
            flexColumn(),
            gap(5),
            widthOf(TaffyDimension.percent(1f)),
            maxWidth(860),
            minWidth(0),
            flexShrink(0)
        );
        results.addWidget(shell);

        addRecipeDetailHeader(shell, record, result);
        if (detailOrigin == RecipeDetailOrigin.plannerProjection) {
            addRecipeProjectionSection(shell, record.projection(), result, detailPlugins);
            addRecipePreviewSection(shell, record, result);
        } else {
            addRecipePreviewSection(shell, record, result);
            addRecipeProjectionSection(shell, record.projection(), result, detailPlugins);
        }
    }

    private void addRecipeDetailHeader(
        WidgetGroup<Widget> parent,
        RecipeDatabaseRecord record,
        @Nullable ProjectionResult result
    ) {
        CirrusCardWidget card = detailCard();
        parent.addWidget(card);
        visibleRecipeDetailSectionCount++;

        WidgetGroup<Widget> header = new WidgetGroup<>();
        header.useStyle(flexRow(), gap(6), minWidth(0), alignItemsCenter());
        CirrusButtonWidget back = new CirrusButtonWidget(detailIconButtonSize, detailIconButtonSize)
                .icon(CirrusTextures.Icon.Small.arrowLeft, CirrusTextures.Icon.Small.arrowLeftSelected)
                .tooltip(
                    detailOrigin == RecipeDetailOrigin.plannerProjection
                            ? this::plannerBackTooltip
                            : this::allResultsTooltip
                ).clickSound(true).onPress(this::closeRecipeDetail);
        back.useStyle(sizeOf(detailIconButtonSize, detailIconButtonSize), flexShrink(0));
        header.addWidget(back);

        WidgetGroup<Widget> title = new WidgetGroup<>();
        title.useStyle(flexColumn(), gap(1), flexGrow(1), minWidth(0));
        title.addWidget(
            CirrusFittedTextWidget.primary(CirrusLangs.Calculator.Database.details.component(shortRecipeLabel(record)))
                    .textPadding(1, 1)
        ).useStyle(heightOf(11), minWidth(0));
        title.addWidget(CirrusFittedTextWidget.muted(Component.literal(recipeLabel(record))).textPadding(1, 1))
                .useStyle(heightOf(10), minWidth(0));
        header.addWidget(title);
        header.addWidget(detailMetadataStrip(record, result));
        header.addWidget(detailActionButtons(record));
        card.addContent(header);
    }

    private void addRecipePreviewSection(
        WidgetGroup<Widget> parent,
        RecipeDatabaseRecord record,
        @Nullable ProjectionResult result
    ) {
        CirrusCardWidget card = detailCard(CirrusLangs.Calculator.Database.preview.component());
        parent.addWidget(card);
        visibleRecipeDetailSectionCount++;
        JeiRecipePreviewWidget jeiPreview = JeiRecipePreviewWidget.create(record.recipe());
        if (jeiPreview != null) {
            visibleRecipeDetailJeiPreview = true;
            card.addContent(jeiPreview);
            return;
        }
        if (result != null && !result.allChanges().isEmpty()) {
            Widget fused = fusedOriginalAndProjectedPreview(record, result);
            if (fused != null) {
                card.addContent(fused);
                return;
            }
        }
        Widget groupedPreview = recipeContentPreviewGroups(record.recipe(), record.projection(), null);
        if (recipeContentPreviewHasContent(record.projection(), null)) {
            card.addContent(groupedPreview);
            return;
        }
        card.addContent(
            CirrusFittedTextWidget.muted(CirrusLangs.Calculator.Database.empty.component()).textPadding(2, 1)
        ).useStyle(heightOf(14), minWidth(0));
    }

    private @Nullable Widget fusedOriginalAndProjectedPreview(RecipeDatabaseRecord record, ProjectionResult result) {
        RecipeProjection original = record.projection();
        RecipeProjection projected = result.projected();
        ExecutionRecipeLayoutPreviewWidget originalPreview = ExecutionRecipeLayoutPreviewWidget
                .create(record.recipe(), original, null);
        ProjectionRecipeViewWidget projectedPreview = ProjectionRecipeViewWidget.create(record.recipe(), result);
        if (originalPreview == null && projectedPreview == null) {
            return null;
        }

        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(flexRow(), UIStyles.flexWrap(), alignItemsCenter(), gap(8), minWidth(0), flexShrink(0));

        if (originalPreview != null) {
            int origIn = original == null ? originalPreview.inputSlotCount() : original.inputs().size();
            int origOut = original == null ? originalPreview.outputSlotCount() : original.outputs().size();
            WidgetGroup<Widget> origPanel = detailSubPanel(
                Component.literal(
                    CirrusLangs.Calculator.Database.candidatesOriginal.component().getString() + " \u00b7 " + origIn
                            + " in \u2192 " + origOut + " out"
                )
            );
            origPanel.useStyle(minWidth(142), flexShrink(0));
            origPanel.addWidget(boundedPreviewViewport(originalPreview, 280, 176));
            row.addWidget(origPanel);
        }

        row.addWidget(new TransformBridgeWidget(result));

        if (projectedPreview != null) {
            int projIn = projected.inputs().size();
            int projOut = projected.outputs().size();
            WidgetGroup<Widget> projPanel = detailSubPanel(
                Component.literal(
                    CirrusLangs.Calculator.Database.candidatesProjected.component().getString() + " \u00b7 " + projIn
                            + " in \u2192 " + projOut + " out"
                )
            );
            projPanel.useStyle(minWidth(142), flexShrink(0));
            projPanel.addWidget(boundedPreviewViewport(projectedPreview, 300, 176));
            row.addWidget(projPanel);
        }

        return row;
    }

    private Widget boundedPreviewViewport(Widget preview, int maxW, int maxH) {
        float w = preview.style().layoutStyle().size.width.getValue();
        float h = preview.style().layoutStyle().size.height.getValue();
        if (w <= maxW && h <= maxH) {
            return preview;
        }
        int clampedW = (int) Math.min(maxW, Math.max(80f, w));
        int clampedH = (int) Math.min(maxH, Math.max(44f, h));
        WidgetGroup<Widget> viewport = new WidgetGroup<>();
        viewport.useStyle(sizeOf(clampedW, clampedH), overflow(Overflow.HIDDEN), flexShrink(0));
        CirrusThemeTextures textures = CirrusUiTheme.textures(this);
        ScrollState scroll = CirrusScroll.longVerticalState(12).smooth(true).smoothSpeed(0.35f)
                .trackTexture(textures.scrollTrack()).thumbTexture(textures.scrollThumb()).scrollbarWidth(5)
                .minThumbSize(14);
        viewport.useEffect(UIEffects.scrollable(scroll));
        viewport.addWidget(preview);
        return viewport;
    }

    private static final class TransformBridgeWidget extends Widget {
        private final int changeCount;
        private final boolean runnable;

        private TransformBridgeWidget(ProjectionResult result) {
            this.changeCount = result.allChanges().size();
            this.runnable = result.runnable();
            useStyle(sizeOf(84, 48), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 0 || h <= 0) {
                return;
            }
            CirrusPalette p = CirrusUiTheme.palette(this);
            boolean dark = OreUiPaint.isDark(p);
            int accent = runnable ? p.focusRing() : p.ruleHardBan();
            int casing = dark ? OreUiPaint.outerInk(p) : p.cardSurface();

            Component badge = Component.literal("+" + changeCount + " edits");
            int bw = ChromeText.width(canvas, badge) + 10;
            OreUiPaint.tagPill(canvas, Math.max(0, (w - bw) / 2), 2, OreUiPaint.minPillHeight, badge, accent, p);

            int midY = h / 2 + 2;
            int ax0 = 8;
            int ax1 = w - 8;
            int stemEnd = Math.max(ax0 + 4, ax1 - 8);
            canvas.fill(ax0, midY - 2, Math.max(1, stemEnd - ax0), 4, casing);
            canvas.fill(ax0, midY - 1, Math.max(1, stemEnd - ax0), 2, accent);
            if (runnable && !OreUiMotion.reducedMotion() && stemEnd - ax0 >= 12) {
                float t = OreUiMotion.cycle01(OreUiMotion.nowMs(), 1500L, 0f, false);
                int pulseX = Math.round(OreUiMotion.lerp(ax0, stemEnd - 7, t));
                canvas.fill(pulseX, midY - 1, 7, 2, OreUiPaint.lighten(accent, 0.52f));
            }
            DagEdgeRenderer.drawTriangleArrow(canvas, ax0, midY, ax1 + 0.7f, midY, 10.0f, 4.8f, casing);
            DagEdgeRenderer.drawTriangleArrow(canvas, ax0, midY, ax1, midY, 8.6f, 4.0f, accent);

            Component status = Component.literal(runnable ? "PROJECTED" : "BLOCKED");
            int sw = ChromeText.width(canvas, status);
            ChromeText.draw(canvas, status, Math.max(0, (w - sw) / 2), h - 11, runnable ? p.costS() : p.ruleHardBan());
        }
    }

    private Widget detailMetadataStrip(RecipeDatabaseRecord record, @Nullable ProjectionResult result) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(flexRow(), flexNoWrap(), alignItemsCenter(), gap(4), flexShrink(0));
        row.addWidget(
            detailMetadataChip(
                Component.literal(record.database().name()),
                CirrusLangs.Calculator.Database.database.component(),
                Component.literal(record.database().name()),
                82,
                54,
                false,
                CirrusPalette::textSecondary
            )
        );
        row.addWidget(
            detailMetadataChip(
                Component.literal(shortNamespace(record.recipe().systemId())),
                CirrusLangs.Calculator.Database.system.component(),
                Component.literal(record.recipe().systemId().toString()),
                208,
                110,
                false,
                CirrusPalette::focusRing
            )
        );
        boolean runnable = result != null && result.runnable();
        row.addWidget(
            detailMetadataChip(
                (runnable
                        ? CirrusLangs.Calculator.Database.effectRunnableYes
                        : CirrusLangs.Calculator.Database.effectRunnableNo).component(),
                CirrusLangs.Calculator.Database.effectRunnable.component(),
                (runnable
                        ? CirrusLangs.Calculator.Database.effectRunnableYes
                        : CirrusLangs.Calculator.Database.effectRunnableNo).component(),
                40,
                34,
                false,
                runnable ? CirrusPalette::costS : CirrusPalette::ruleHardBan
            )
        );
        return row;
    }

    private Widget detailActionButtons(RecipeDatabaseRecord record) {
        WidgetGroup<Widget> actions = new WidgetGroup<>();
        actions.useStyle(flexRow(), flexNoWrap(), alignItemsCenter(), gap(3), flexShrink(0));

        CirrusButtonWidget planButton = new CirrusButtonWidget(detailIconButtonSize, detailIconButtonSize)
                .icon(CirrusTextures.Icon.calculatorTarget)
                .tooltip(() -> recipeActionTooltip(record, ResultCardAction.setCalculatorTarget))
                .clickSound(false)
                .onPress(() -> activateRecipeCard(record, ResultCardAction.setCalculatorTarget, true, true));
        planButton.useStyle(sizeOf(detailIconButtonSize, detailIconButtonSize), flexShrink(0));
        actions.addWidget(planButton);

        CirrusButtonWidget executeButton = new CirrusButtonWidget(detailIconButtonSize, detailIconButtonSize)
                .icon(CirrusTextures.Icon.start)
                .tooltip(() -> recipeActionTooltip(record, ResultCardAction.setExecutionTarget))
                .clickSound(false)
                .onPress(() -> activateRecipeCard(record, ResultCardAction.setExecutionTarget, true, true));
        executeButton.useStyle(sizeOf(detailIconButtonSize, detailIconButtonSize), flexShrink(0));
        actions.addWidget(executeButton);

        return actions;
    }

    private Widget detailMetadataChip(
        Component value,
        Component title,
        Component tooltipValue,
        int baseWidth,
        int minChipWidth,
        boolean grow,
        ToIntFunction<CirrusPalette> textColor
    ) {
        CirrusFittedTextWidget chip = new CirrusFittedTextWidget(value, textColor)
                .align(CirrusFittedTextWidget.Align.center);
        chip.textPadding(4, 1);
        if (grow) {
            chip.useStyle(heightOf(15), widthOf(baseWidth), flexGrow(1), flexShrink(1), minWidth(minChipWidth));
        } else {
            chip.useStyle(heightOf(15), widthOf(baseWidth), minWidth(minChipWidth), flexShrink(0));
        }
        bindThemedSurface(chip, "cirrus-page", CirrusThemeTextures::inset);
        chip.onHoverTooltip((mouseX, mouseY) -> {
            Tooltip tooltip = Tooltip.create();
            tooltip.add(title, Tooltip.title);
            tooltip.add(tooltipValue);
            return tooltip;
        });
        return chip;
    }

    private void addRecipeProjectionSection(
        WidgetGroup<Widget> parent,
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result,
        List<ProjectionPlugin> detailPlugins
    ) {
        ProjectionPlugin selected = selectedProjectionPlugin(detailPlugins);

        CirrusCardWidget card = detailCard(CirrusLangs.Calculator.Database.projection.component());
        parent.addWidget(card);
        visibleRecipeDetailSectionCount++;

        WidgetGroup<Widget> workspace = new WidgetGroup<>();
        workspace.useStyle(
            flexRow(),
            flexNoWrap(),
            alignItemsStretch(),
            gap(detailProjectionPanelGap),
            widthOf(TaffyDimension.percent(1f)),
            maxWidth(848),
            minWidth(0),
            minHeight(detailProjectionWorkspaceMinHeight)
        );
        card.addContent(workspace);

        ProjectionResult.PluginSummary selectedSummary = selected == null
                ? null
                : result == null ? ProjectionResult.PluginSummary.empty(selected) : result.pluginSummary(selected);
        int maxOverviewWidth = Math.max(
            240,
            860
                    - detailCardPadding * 2
                    - detailProjectionControlPanelWidth
                    - detailProjectionPanelGap
                    - detailProjectionControlMarginLeft
        );
        Widget overview = projectionOverviewPanel(
            selectedRecipeDetail == null ? null : selectedRecipeDetail.recipe(),
            projection,
            result,
            detailPlugins,
            selected,
            selectedSummary,
            maxOverviewWidth - 16
        );
        overview.useStyle(
            flexGrow(1),
            flexShrink(1),
            flexBasisPx(0f),
            minWidth(0),
            maxWidth(maxOverviewWidth),
            minHeight(detailProjectionWorkspaceMinHeight)
        );
        workspace.addWidget(overview);

        Widget controls = projectionControlPanel(projection, result, detailPlugins, selected);
        controls.useStyle(
            widthOf(detailProjectionControlPanelWidth),
            maxWidth(detailProjectionControlPanelWidth),
            minWidth(detailProjectionControlPanelWidth),
            minHeight(detailProjectionControlPanelHeight),
            flexGrow(0),
            flexShrink(0),
            marginLeft(detailProjectionControlMarginLeft)
        );
        workspace.addWidget(controls);
    }

    private Widget projectionOverviewPanel(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result,
        List<ProjectionPlugin> detailPlugins,
        @Nullable ProjectionPlugin selected,
        ProjectionResult.@Nullable PluginSummary selectedSummary,
        int preferredPipelineWidth
    ) {
        WidgetGroup<Widget> panel = detailSubPanel(CirrusLangs.Calculator.Database.effects.component());
        boolean showAll = projectionDiffShowAll && detailPlugins.size() > 1;
        panel.addWidget(
            new ProjectionPipelineWidget(
                projection,
                result,
                detailPlugins,
                showAll ? null : selected,
                this::projectionPluginEnabled,
                this::selectProjectionDiffScope,
                preferredPipelineWidth
            )
        );
        if (showAll) {
            int totalAllChanges = result == null ? 0 : result.allChanges().size();
            panel.addWidget(projectionScopeHeader(null, totalAllChanges, true, detailPlugins.size() > 1));
        } else if (selected != null) {
            int selectedCount = selectedSummary == null ? 0 : selectedSummary.totalChangeCount();
            panel.addWidget(projectionScopeHeader(selected, selectedCount, false, detailPlugins.size() > 1));
        }

        ProjectionRecipeViewWidget projectionView = result != null
                ? ProjectionRecipeViewWidget.create(recipe, result)
                : ProjectionRecipeViewWidget.create(recipe, projection);
        if (projectionView != null) {
            panel.addWidget(projectionView);
        }

        boolean hasVisibleChanges = result != null
                && (showAll
                        ? !result.allChanges().isEmpty()
                        : (selected != null && selectedSummary != null && selectedSummary.hasChanges()));
        if (!hasVisibleChanges || result == null) {
            panel.addWidget(
                CirrusWrappedTextWidget.muted(CirrusLangs.Calculator.Database.effectsNone).padding(2).maxLines(2)
            ).useStyle(heightOf(20), minWidth(0));
        } else {
            panel.addWidget(projectionEffectMergeRow());
            ProjectionDisplayModel displayModel = result.toDisplayModel(
                new ProjectionDisplayModel.Options(
                    true,
                    projectionEffectsMerged,
                    showAll || selected == null ? null : selected.id()
                )
            );
            List<EffectRowData> inputRows = changeRowsToData(displayModel.changeRows(SlotChannel.input));
            List<EffectRowData> outputRows = changeRowsToData(displayModel.changeRows(SlotChannel.output));
            List<EffectRowData> metaRows = changeRowsToData(displayModel.metaChangeRows());
            panel.addWidget(effectSummaryStrip(inputRows.size(), outputRows.size(), metaRows.size()));
            addEffectGroup(panel, CirrusLangs.Calculator.Database.detailInputs.component(), inputRows);
            addEffectGroup(panel, CirrusLangs.Calculator.Database.detailOutputs.component(), outputRows);
            addEffectGroup(panel, CirrusLangs.Calculator.Database.effects.component(), metaRows);
        }
        return panel;
    }

    private Widget projectionScopeHeader(
        @Nullable ProjectionPlugin selected,
        int effectCount,
        boolean showAll,
        boolean multiPlugin
    ) {
        WidgetGroup<Widget> header = new WidgetGroup<>();
        header.useStyle(flexRow(), alignItemsCenter(), gap(4), minWidth(0), minHeight(20));

        Component titleText = showAll || selected == null
                ? CirrusLangs.Calculator.Database.pipelineAllChanges.component()
                : Component.translatable(selected.labelKey());
        CirrusWrappedTextWidget label = CirrusWrappedTextWidget.primary(titleText).padding(1).maxLines(2);
        label.useStyle(flexGrow(1), minWidth(0), minHeight(20));
        header.addWidget(label);

        if (multiPlugin && !showAll) {
            CirrusButtonWidget showAllBtn = new CirrusButtonWidget(40, 15)
                    .label(CirrusLangs.Calculator.Database.pipelineAll.component())
                    .clickSound(true)
                    .onPress(this::selectAllProjectionChanges);
            showAllBtn.useStyle(sizeOf(40, 15), flexShrink(0));
            header.addWidget(showAllBtn);
        }

        CirrusFittedTextWidget count = new CirrusFittedTextWidget(
            Component.literal(String.valueOf(effectCount)),
            effectCount == 0 ? CirrusPalette::textMuted : CirrusPalette::focusRing
        ).align(CirrusFittedTextWidget.Align.center);
        count.useStyle(widthOf(24), heightOf(14), flexShrink(0));
        bindThemedSurface(count, "cirrus-page", CirrusThemeTextures::inset);
        count.onHoverTooltip((mouseX, mouseY) -> {
            Tooltip tooltip = Tooltip.create();
            tooltip.add(CirrusLangs.Calculator.Database.effects.component(), Tooltip.title);
            tooltip.add(CirrusLangs.Calculator.Database.pluginEffects.component(effectCount));
            return tooltip;
        });
        header.addWidget(count);

        return header;
    }

    private Widget projectionControlPanel(
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result,
        List<ProjectionPlugin> detailPlugins,
        @Nullable ProjectionPlugin selected
    ) {
        WidgetGroup<Widget> panel = detailSubPanel(CirrusLangs.Calculator.Database.effectSettings.component());
        panel.useStyle(overflow(Overflow.HIDDEN));

        WidgetGroup<Widget> scrollBody = new WidgetGroup<>();
        scrollBody.setInteractive(true);
        scrollBody.useStyle(
            flexColumn(),
            gap(4),
            flexGrow(1),
            flexShrink(1),
            flexBasisPx(0f),
            minWidth(0),
            minHeight(0),
            paddingRight(detailProjectionControlScrollbarWidth + 3)
        );

        String recipeKey = selectedRecipeDetail == null ? null : String.valueOf(selectedRecipeDetail.recipe().id());
        float savedScrollY = 0f;
        if (projectionControlScrollState != null && Objects.equals(recipeKey, projectionControlScrollRecipeKey)) {
            savedScrollY = projectionControlScrollState.targetScrollY();
        }
        projectionControlScrollRecipeKey = recipeKey;

        CirrusThemeTextures initialTextures = CirrusUiTheme.textures(this);
        ScrollState scrollState = CirrusScroll.longVerticalState(12).smooth(true).smoothSpeed(0.22f)
                .trackTexture(initialTextures.scrollTrack()).thumbTexture(initialTextures.scrollThumb())
                .scrollbarWidth(detailProjectionControlScrollbarWidth).minThumbSize(14).viewportInset(0, 0, 0, 0);
        scrollState.showScrollbar(true);
        float[] pendingRestoreY = {savedScrollY > 0f ? savedScrollY : -1f};
        projectionControlScrollState = scrollState;
        scrollBody.useEffect(UIEffects.scrollable(scrollState));
        panel.onRender((canvas, mx, my, pt, self, ctx) -> {
            if (pendingRestoreY[0] > 0f && scrollState.maxScrollY() > 0) {
                scrollState.jumpTo(0f, pendingRestoreY[0]);
                pendingRestoreY[0] = -1f;
            }
        });
        scrollBody.onMount((scene, context, handle) -> CirrusUiTheme.bindThemeListener(scrollBody, handle, () -> {
            CirrusThemeTextures textures = CirrusUiTheme.textures(this);
            scrollState.trackTexture(textures.scrollTrack()).thumbTexture(textures.scrollThumb());
        }));
        panel.addWidget(scrollBody);

        if (detailPlugins.isEmpty()) {
            scrollBody.addWidget(
                CirrusWrappedTextWidget.muted(CirrusLangs.Calculator.Database.pluginsNone).padding(2).maxLines(2)
            ).useStyle(heightOf(22), minWidth(0));
            return panel;
        }

        scrollBody.addWidget(projectionProfilePanel(selectedRecipeDetail));
        scrollBody.addWidget(projectionPluginPanel(result, detailPlugins));
        if (selected != null) {
            scrollBody.addWidget(projectionConfigurationPanel(selected, detailPlugins, projection));
        }
        Widget discoveryPanel = projectionDiscoveryAndOverridesPanel(selectedRecipeDetail, projection, result);
        if (discoveryPanel != null) {
            scrollBody.addWidget(discoveryPanel);
        }
        return panel;
    }

    private Widget projectionEffectMergeRow() {
        Widget row = projectionSwitchRow(
            CirrusLangs.Calculator.Database.effectsMerge.component(),
            () -> projectionEffectsMerged,
            this::setProjectionEffectsMerged,
            this::projectionEffectMergeTooltip
        );
        row.useStyle(minWidth(0), padding(detailProjectionRowPadding), boxSizingBorderBox());
        return row;
    }

    private static ToIntFunction<CirrusPalette> projectionPluginAccent(
        ProjectionPlugin plugin,
        List<ProjectionPlugin> detailPlugins
    ) {
        if (plugin.id().equals(ProjectionPlugin.builtin.id())) {
            return CirrusPalette::costS;
        }
        int idx = 0;
        for (int i = 0; i < detailPlugins.size(); i++) {
            if (detailPlugins.get(i).id().equals(plugin.id())) {
                idx = i;
                break;
            }
        }
        return switch (idx % 4) {
            case 0 -> CirrusPalette::focusRing;
            case 1 -> CirrusPalette::costC;
            case 2 -> CirrusPalette::costH;
            default -> CirrusPalette::costP;
        };
    }

    private Widget projectionProfilePanel(@Nullable RecipeDatabaseRecord record) {
        WidgetGroup<Widget> panel = detailSubPanel(Component.translatable("cirrus.ui.projection.profiles_title"));

        List<ProjectionProfile> profiles = projectionProfileStore.profiles();
        ProjectionProfile current = projectionProfileStore.findProfile(activeProjectionProfileId)
                .orElseGet(projectionProfileStore::activeProfile);
        activeProjectionProfileId = current.id();

        WidgetGroup<Widget> selectRow = new WidgetGroup<>();
        selectRow.useStyle(flexRow(), alignItemsCenter(), gap(3), minWidth(0));

        CirrusChoiceBoxWidget<String> profileChoice = new CirrusChoiceBoxWidget<>(72);
        for (ProjectionProfile profile : profiles) {
            Component label = profile.isDefault()
                    ? Component.translatable("cirrus.ui.projection.profile_default_name")
                    : Component.literal(profile.name());
            profileChoice.option(profile.id(), label);
        }
        profileChoice.value(current.id());
        profileChoice.tooltip(() -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.profile_select_tip")));
        profileChoice.onChanged(this::selectProjectionProfile);
        profileChoice.useStyle(flexGrow(1), heightOf(16), minWidth(40));
        selectRow.addWidget(profileChoice);

        CirrusButtonWidget saveBtn = new CirrusButtonWidget(18, 16)
                .icon(CirrusTextures.Icon.Projection.save)
                .activeDot(() -> projectionProfileDirty)
                .clickSound(true).onPress(this::saveCurrentProjectionProfile);
        saveBtn.useStyle(flexShrink(0));
        saveBtn.onHoverTooltip(
            (mx, my) -> Tooltip.create()
                    .add(
                        Component.translatable(
                            projectionProfileDirty
                                    ? "cirrus.ui.projection.profile_save_dirty"
                                    : "cirrus.ui.projection.profile_save"
                        ),
                        Tooltip.title
                    )
                    .add(Component.translatable("cirrus.ui.projection.profile_save_tip"))
        );
        selectRow.addWidget(saveBtn);

        CirrusButtonWidget saveAsBtn = new CirrusButtonWidget(18, 16)
                .icon(CirrusTextures.Icon.Projection.saveAs)
                .clickSound(true).onPress(this::saveAsNewProjectionProfile);
        saveAsBtn.useStyle(flexShrink(0));
        saveAsBtn.onHoverTooltip(
            (mx, my) -> Tooltip.create()
                    .add(Component.translatable("cirrus.ui.projection.profile_save_as"), Tooltip.title)
                    .add(Component.translatable("cirrus.ui.projection.profile_save_as_tip"))
        );
        selectRow.addWidget(saveAsBtn);

        if (!current.isDefault()) {
            CirrusButtonWidget delBtn = new CirrusButtonWidget(18, 16)
                    .icon(CirrusTextures.Icon.delete)
                    .clickSound(true).onPress(() -> deleteProjectionProfile(current.id()));
            delBtn.useStyle(flexShrink(0));
            delBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.profile_delete_tip")));
            selectRow.addWidget(delBtn);
        }
        panel.addWidget(selectRow);

        // Scope binding row: pressed OreUI toggle buttons with pixel-art OreUI icons
        WidgetGroup<Widget> bindRow = new WidgetGroup<>();
        bindRow.useStyle(flexRow(), alignItemsCenter(), gap(3), heightOf(16), minWidth(0), flexShrink(0));

        Namespace recSysId = record == null ? null : record.recipe().systemId();
        ResourceLocation recId = record == null ? null : record.recipe().id();
        boolean isRecipeBound = recSysId != null
                && recId != null
                && Objects.equals(
                    projectionProfileStore.recipeDefaultProfileId(recSysId, recId).orElse(null),
                    current.id()
                );
        boolean isSystemBound = recSysId != null
                && Objects.equals(
                    projectionProfileStore.systemDefaultProfileId(recSysId).orElse(null),
                    current.id()
                );
        boolean isGlobalActive = Objects.equals(projectionProfileStore.activeProfileId(), current.id());

        if (recSysId != null && recId != null) {
            CirrusButtonWidget recipeDefaultBtn = new CirrusButtonWidget(44, 16)
                    .icon(CirrusTextures.Icon.Projection.scopeRecipe)
                    .label(Component.translatable("cirrus.ui.projection.scope_recipe"))
                    .compressLabelToBaseWidth(true)
                    .selected(() -> isRecipeBound)
                    .clickSound(true).onPress(() -> toggleRecipeDefaultProjectionProfile(recSysId, recId));
            recipeDefaultBtn.useStyle(flexGrow(1), minWidth(0));
            recipeDefaultBtn.onHoverTooltip(
                (mx, my) -> Tooltip.create()
                        .add(Component.translatable("cirrus.ui.projection.bind_recipe"), Tooltip.title)
                        .add(Component.translatable("cirrus.ui.projection.bind_recipe_tip"))
            );
            bindRow.addWidget(recipeDefaultBtn);
        }
        if (recSysId != null) {
            CirrusButtonWidget systemDefaultBtn = new CirrusButtonWidget(44, 16)
                    .icon(CirrusTextures.Icon.Projection.scopeSystem)
                    .label(Component.translatable("cirrus.ui.projection.scope_system"))
                    .compressLabelToBaseWidth(true)
                    .selected(() -> isSystemBound)
                    .clickSound(true).onPress(() -> toggleSystemDefaultProjectionProfile(recSysId));
            systemDefaultBtn.useStyle(flexGrow(1), minWidth(0));
            systemDefaultBtn.onHoverTooltip(
                (mx, my) -> Tooltip.create()
                        .add(Component.translatable("cirrus.ui.projection.bind_system"), Tooltip.title)
                        .add(Component.translatable("cirrus.ui.projection.bind_system_tip"))
            );
            bindRow.addWidget(systemDefaultBtn);
        }
        CirrusButtonWidget globalDefaultBtn = new CirrusButtonWidget(44, 16)
                .icon(CirrusTextures.Icon.Projection.scopeGlobal)
                .label(Component.translatable("cirrus.ui.projection.scope_global"))
                .compressLabelToBaseWidth(true)
                .selected(() -> isGlobalActive)
                .clickSound(true).onPress(this::setGlobalDefaultProjectionProfile);
        globalDefaultBtn.useStyle(flexGrow(1), minWidth(0));
        globalDefaultBtn.onHoverTooltip(
            (mx, my) -> Tooltip.create()
                    .add(Component.translatable("cirrus.ui.projection.bind_global"), Tooltip.title)
                    .add(Component.translatable("cirrus.ui.projection.bind_global_tip"))
        );
        bindRow.addWidget(globalDefaultBtn);
        panel.addWidget(bindRow);

        return panel;
    }

    private @Nullable Widget projectionDiscoveryAndOverridesPanel(
        @Nullable RecipeDatabaseRecord record,
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result
    ) {
        if (record == null || projection == null) {
            return null;
        }
        Namespace systemId = record.recipe().systemId();
        ResourceLocation recipeId = record.recipe().id();
        if (recipeId == null) {
            return null;
        }
        RecipeProjection finalProj = result == null ? projection : result.projected();
        List<HeuristicCandidate> candidates = finalProj.attribute(ProjectionKeys.heuristicCandidates);
        if (candidates == null) {
            candidates = List.of();
        }
        ProjectionOverrideSnapshot snapshot = projectionProfileStore.overrideSnapshot();
        Map<String, ProjectionRuleOverride> recipeSlotRules = snapshot.recipeSlotMap(systemId, recipeId);

        Map<String, ResourceLocation> slotItemIds = new LinkedHashMap<>();
        Map<String, RecipeContent> slotContents = new LinkedHashMap<>();
        Map<String, String> slotLabels = new LinkedHashMap<>();
        for (ProjectionSlot<InputContent> slot : projection.inputSlots()) {
            String key = slot.address().key();
            slotContents.put(key, slot.content());
            ResourceLocation itemId = extractSlotItemId(slot.content());
            if (itemId != null) {
                slotItemIds.put(key, itemId);
            }
            slotLabels.put(key, formatSlotLabel(slot.address(), itemId));
        }
        Map<ResourceLocation, ProjectionRuleOverride> matchingItemRules = new LinkedHashMap<>();
        for (ResourceLocation itemId : slotItemIds.values()) {
            ProjectionRuleOverride rule = snapshot.findItem(itemId);
            if (rule != null) {
                matchingItemRules.putIfAbsent(itemId, rule);
            }
        }

        WidgetGroup<Widget> panel = detailSubPanel(Component.translatable("cirrus.ui.projection.discovery_title"));
        panel.useStyle(flexShrink(0), minWidth(0));

        boolean hasAboveCustom = addActiveOverrideRows(
            panel,
            systemId,
            recipeId,
            recipeSlotRules,
            matchingItemRules,
            slotContents,
            slotLabels
        );
        for (HeuristicCandidate candidate : candidates) {
            panel.addWidget(heuristicCandidateRow(systemId, recipeId, candidate, slotContents, slotLabels));
            hasAboveCustom = true;
        }
        if (hasAboveCustom) {
            panel.addWidget(thinDividerWidget());
            panel.addWidget(sectionCaption(Component.translatable("cirrus.ui.projection.override.custom_title")));
        }
        addManualOverrideEditor(panel, systemId, recipeId, projection, slotItemIds, slotContents, slotLabels);
        return panel;
    }

    private boolean addActiveOverrideRows(
        WidgetGroup<Widget> panel,
        Namespace systemId,
        ResourceLocation recipeId,
        Map<String, ProjectionRuleOverride> recipeSlotRules,
        Map<ResourceLocation, ProjectionRuleOverride> matchingItemRules,
        Map<String, RecipeContent> slotContents,
        Map<String, String> slotLabels
    ) {
        boolean any = false;
        for (Map.Entry<String, ProjectionRuleOverride> entry : recipeSlotRules.entrySet()) {
            String slotKey = entry.getKey();
            ProjectionRuleOverride rule = entry.getValue();
            if (rule.action() == ProjectionRuleOverride.Action.dismiss) {
                continue;
            }
            if (!any) {
                panel.addWidget(sectionCaption(Component.translatable("cirrus.ui.projection.override.active_title")));
                any = true;
            }
            boolean isRecipe = ProjectionOverrideSnapshot.recipeWideKey.equals(slotKey);
            String target = isRecipe
                    ? Component.translatable("cirrus.ui.projection.recipe_target").getString()
                    : slotLabels.getOrDefault(slotKey, slotKey);
            String scopeLabel = isRecipe
                    ? Component.translatable("cirrus.ui.projection.scope_recipe").getString()
                    : Component.translatable("cirrus.ui.projection.override.save_slot").getString();
            panel.addWidget(
                activeOverrideRow(
                    slotContents.get(slotKey),
                    overrideSummary(rule),
                    scopeLabel,
                    target,
                    () -> {
                        projectionProfileStore.setRecipeSlotOverride(systemId, recipeId, slotKey, null);
                        preserveScrollOnNextApply = true;
                        requestApplyQuery();
                    }
                )
            );
        }
        for (Map.Entry<ResourceLocation, ProjectionRuleOverride> entry : matchingItemRules.entrySet()) {
            ResourceLocation itemId = entry.getKey();
            ProjectionRuleOverride rule = entry.getValue();
            if (rule.action() == ProjectionRuleOverride.Action.dismiss) {
                continue;
            }
            if (!any) {
                panel.addWidget(sectionCaption(Component.translatable("cirrus.ui.projection.override.active_title")));
                any = true;
            }
            RecipeContent itemPreview = InputContent.fromItemStack(new ItemStack(BuiltInRegistries.ITEM.get(itemId)));
            panel.addWidget(
                activeOverrideRow(
                    itemPreview,
                    overrideSummary(rule),
                    Component.translatable("cirrus.ui.projection.override.save_item").getString(),
                    displayItemName(itemId),
                    () -> {
                        projectionProfileStore.setItemOverride(itemId, null);
                        preserveScrollOnNextApply = true;
                        requestApplyQuery();
                    }
                )
            );
        }
        return any;
    }

    private Widget activeOverrideRow(
        @Nullable RecipeContent content,
        String ruleSummary,
        String scopeTag,
        String fullTarget,
        Runnable onRemove
    ) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(flexRow(), alignItemsCenter(), gap(4), heightOf(18), minWidth(0), flexShrink(0));
        Supplier<Tooltip> tip = () -> Tooltip.create()
                .add(Component.literal(fullTarget), Tooltip.title)
                .add(Component.literal(ruleSummary + " (" + scopeTag + ")"))
                .add(Component.translatable("cirrus.ui.projection.override.remove_tip"));
        row.onHoverTooltip((mx, my) -> tip.get());

        MiniContentSlotWidget icon = new MiniContentSlotWidget(content, 16, tip);
        row.addWidget(icon);

        CirrusFittedTextWidget text = CirrusFittedTextWidget.primary(Component.literal(ruleSummary + " \u00b7 " + scopeTag));
        text.textPadding(1, 1);
        text.useStyle(flexGrow(1), heightOf(14), minWidth(0));
        text.onHoverTooltip((mx, my) -> tip.get());
        row.addWidget(text);

        CirrusButtonWidget clearBtn = new CirrusButtonWidget(16, 16)
                .icon(CirrusTextures.Icon.Projection.close)
                .clickSound(true).onPress(onRemove);
        clearBtn.useStyle(flexShrink(0));
        clearBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.override.remove_tip")));
        row.addWidget(clearBtn);
        return row;
    }

    private Widget heuristicCandidateRow(
        Namespace systemId,
        ResourceLocation recipeId,
        HeuristicCandidate candidate,
        Map<String, RecipeContent> slotContents,
        Map<String, String> slotLabels
    ) {
        boolean highConf = candidate.confidence() == HeuristicCandidate.Confidence.high;
        SlotAddress slotAddr = candidate.slotAddress();
        ResourceLocation itemId = candidate.targetItemId();
        String slotKey = slotAddr == null ? ProjectionOverrideSnapshot.recipeWideKey : slotAddr.key();
        RecipeContent targetContent = slotContents.get(slotKey);

        Component kindName = Component.translatable("cirrus.ui.projection.heuristic.kind_short." + candidate.kind().name());
        String fullTarget = itemId != null
                ? (slotAddr != null ? formatSlotShort(slotAddr) + " \u00b7 " + displayItemName(itemId) : displayItemName(itemId))
                : (slotAddr != null ? slotLabels.getOrDefault(slotKey, formatSlotShort(slotAddr)) : Component.translatable("cirrus.ui.projection.recipe_target").getString());
        Supplier<Tooltip> cardTip = () -> Tooltip.create()
                .add(kindName, Tooltip.title)
                .add(
                    Component.translatable(
                        highConf
                                ? "cirrus.ui.projection.heuristic.conf_high_long"
                                : "cirrus.ui.projection.heuristic.conf_medium_long"
                    )
                )
                .add(Component.literal(fullTarget))
                .add(Component.translatable(candidate.reasonKey()));

        WidgetGroup<Widget> card = new WidgetGroup<>();
        card.useStyle(flexColumn(), gap(3), padding(4), minWidth(0), flexShrink(0));
        bindThemedSurface(card, "cirrus-page", CirrusThemeTextures::inset);
        card.onHoverTooltip((mx, my) -> cardTip.get());

        // Row 1: confidence pip + restrained kind label + dismiss button
        WidgetGroup<Widget> headerRow = new WidgetGroup<>();
        headerRow.useStyle(flexRow(), alignItemsCenter(), gap(4), heightOf(14), minWidth(0), flexShrink(0));
        headerRow.addWidget(new ConfidencePipWidget(highConf));

        CirrusFittedTextWidget titleWidget = CirrusFittedTextWidget.primary(kindName);
        titleWidget.textPadding(0, 1);
        titleWidget.useStyle(flexGrow(1), heightOf(13), minWidth(0));
        titleWidget.onHoverTooltip((mx, my) -> cardTip.get());
        headerRow.addWidget(titleWidget);

        CirrusButtonWidget dismissBtn = new CirrusButtonWidget(15, 15)
                .icon(CirrusTextures.Icon.Projection.close)
                .clickSound(true).onPress(() -> {
                    projectionProfileStore.setRecipeSlotOverride(systemId, recipeId, slotKey, ProjectionRuleOverride.dismiss());
                    preserveScrollOnNextApply = true;
                    requestApplyQuery();
                });
        dismissBtn.useStyle(flexShrink(0));
        dismissBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.heuristic.dismiss_tip")));
        headerRow.addWidget(dismissBtn);
        card.addWidget(headerRow);

        // Row 2: visual target item icon + concise item name (+ inline numeric value & unit if applicable)
        long initialVal = Math.max(1L, candidate.suggestedValue());
        long[] valBox = {initialVal};
        WidgetGroup<Widget> targetRow = new WidgetGroup<>();
        targetRow.useStyle(flexRow(), alignItemsCenter(), gap(4), heightOf(18), minWidth(0), flexShrink(0));
        targetRow.addWidget(new MiniContentSlotWidget(targetContent, 16, cardTip));

        String shortTarget = itemId != null ? displayItemName(itemId) : fullTarget;
        CirrusFittedTextWidget subWidget = CirrusFittedTextWidget.muted(Component.literal(shortTarget));
        subWidget.textPadding(0, 1);
        subWidget.useStyle(flexGrow(1), heightOf(13), minWidth(0));
        subWidget.onHoverTooltip((mx, my) -> cardTip.get());
        targetRow.addWidget(subWidget);

        if (candidateUsesValue(candidate.kind())) {
            long maxVal = candidate.kind() == HeuristicCandidate.Kind.toolRepair ? 100L : 100_000_000L;
            NumberInputWidget numInput = NumberInputWidget.create(initialVal)
                    .setRange(1L, maxVal).setScrollStep(1L)
                    .onValueChanged(v -> valBox[0] = v);
            numInput.useStyle(sizeOf(38, 15), flexShrink(0));
            String unitKey = candidateUnitKey(candidate.kind());
            numInput.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable(unitKey + "_tip")));
            targetRow.addWidget(numInput);

            CirrusFittedTextWidget unitLabel = CirrusFittedTextWidget.muted(Component.translatable(unitKey));
            unitLabel.textPadding(1, 0);
            unitLabel.useStyle(heightOf(13), flexShrink(0));
            unitLabel.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable(unitKey + "_tip")));
            targetRow.addWidget(unitLabel);
        }
        card.addWidget(targetRow);

        // Row 3: clear scoped action buttons with vector icons & descriptive tooltips
        WidgetGroup<Widget> actions = new WidgetGroup<>();
        actions.useStyle(flexRow(), alignItemsCenter(), gap(3), heightOf(16), minWidth(0), flexShrink(0));

        if (candidate.kind() == HeuristicCandidate.Kind.chanceNormalization) {
            CirrusButtonWidget avgBtn = new CirrusButtonWidget(54, 15)
                    .label(Component.translatable("cirrus.ui.projection.opt.chance_mode.average"))
                    .compressLabelToBaseWidth(true)
                    .clickSound(true).onPress(
                        () -> setProjectionContextValue(
                            BuiltinProjectionOptions.chanceNormalizationMode,
                            ChanceNormalizationMode.average
                        )
                    );
            avgBtn.useStyle(flexGrow(1), minWidth(0));
            avgBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.opt.chance_mode.desc")));
            actions.addWidget(avgBtn);

            CirrusButtonWidget stripBtn = new CirrusButtonWidget(44, 15)
                    .label(Component.translatable("cirrus.ui.projection.opt.chance_mode.strip"))
                    .compressLabelToBaseWidth(true)
                    .clickSound(true).onPress(
                        () -> setProjectionContextValue(
                            BuiltinProjectionOptions.chanceNormalizationMode,
                            ChanceNormalizationMode.strip
                        )
                    );
            stripBtn.useStyle(flexGrow(1), minWidth(0));
            stripBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.opt.chance_mode.desc")));
            actions.addWidget(stripBtn);
        } else {
            if (itemId != null && candidate.recommendedScope() == HeuristicCandidate.Scope.content) {
                String itemName = displayItemName(itemId);
                CirrusButtonWidget itemBtn = new CirrusButtonWidget(46, 16)
                        .icon(CirrusTextures.Icon.Projection.ruleItem)
                        .label(Component.translatable("cirrus.ui.projection.override.save_item"))
                        .compressLabelToBaseWidth(true)
                        .clickSound(true).onPress(() -> {
                            projectionProfileStore.setItemOverride(itemId, buildRuleForCandidate(candidate, valBox[0]));
                            preserveScrollOnNextApply = true;
                            requestApplyQuery();
                        });
                itemBtn.useStyle(flexGrow(1), minWidth(0));
                itemBtn.onHoverTooltip(
                    (mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.override.save_item_tip", itemName))
                );
                actions.addWidget(itemBtn);
            }
            if (candidate.kind() == HeuristicCandidate.Kind.durabilityTool && itemId != null) {
                CirrusButtonWidget feBtn = new CirrusButtonWidget(34, 16)
                        .icon(CirrusTextures.Icon.Projection.ruleFe)
                        .label(Component.literal("FE"))
                        .compressLabelToBaseWidth(true)
                        .clickSound(true).onPress(() -> {
                            long feRate = defaultFePerDurability();
                            projectionProfileStore.setItemOverride(
                                itemId,
                                ProjectionRuleOverride.durabilityToEnergy((int) Math.min(Integer.MAX_VALUE, valBox[0]), feRate)
                            );
                            preserveScrollOnNextApply = true;
                            requestApplyQuery();
                        });
                feBtn.useStyle(flexShrink(0));
                feBtn.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.override.to_fe_tip")));
                actions.addWidget(feBtn);
            }
            CirrusButtonWidget slotBtn = new CirrusButtonWidget(46, 16)
                    .icon(slotAddr == null ? CirrusTextures.Icon.Projection.scopeRecipe : CirrusTextures.Icon.Projection.ruleSlot)
                    .label(
                        Component.translatable(
                            slotAddr == null
                                    ? "cirrus.ui.projection.override.apply_recipe"
                                    : "cirrus.ui.projection.override.save_slot"
                        )
                    )
                    .compressLabelToBaseWidth(true)
                    .clickSound(true).onPress(() -> {
                        projectionProfileStore.setRecipeSlotOverride(
                            systemId,
                            recipeId,
                            slotKey,
                            buildRuleForCandidate(candidate, valBox[0])
                        );
                        preserveScrollOnNextApply = true;
                        requestApplyQuery();
                    });
            slotBtn.useStyle(flexGrow(1), minWidth(0));
            slotBtn.onHoverTooltip(
                (mx, my) -> Tooltip.create().add(
                    slotAddr == null
                            ? Component.translatable("cirrus.ui.projection.override.apply_recipe_tip")
                            : Component.translatable("cirrus.ui.projection.override.save_slot_tip", fullTarget)
                )
            );
            actions.addWidget(slotBtn);
        }

        card.addWidget(actions);
        return card;
    }

    private void addManualOverrideEditor(
        WidgetGroup<Widget> panel,
        Namespace systemId,
        ResourceLocation recipeId,
        RecipeProjection projection,
        Map<String, ResourceLocation> slotItemIds,
        Map<String, RecipeContent> slotContents,
        Map<String, String> slotLabels
    ) {
        List<String> slotKeys = new ArrayList<>();
        for (ProjectionSlot<InputContent> slot : projection.inputSlots()) {
            slotKeys.add(slot.address().key());
        }
        slotKeys.add(ProjectionOverrideSnapshot.recipeWideKey);
        if (manualOverrideSlotKey.isEmpty() || !slotKeys.contains(manualOverrideSlotKey)) {
            manualOverrideSlotKey = slotKeys.get(0);
        }

        // Row 1: Visual clickable target strip (real 18x18 input slot icons + Recipe icon)
        WidgetGroup<Widget> targetStrip = new WidgetGroup<>();
        targetStrip.useStyle(flexRow(), UIStyles.flexWrap(), alignItemsCenter(), gap(3), minWidth(0), flexShrink(0));
        for (ProjectionSlot<InputContent> slot : projection.inputSlots()) {
            String key = slot.address().key();
            String shortSlot = formatSlotShort(slot.address());
            ResourceLocation itemId = slotItemIds.get(key);
            String itemName = itemId != null ? displayItemName(itemId) : ProjectionDiffTemplates.contentTitle(slot.content()).getString();
            boolean selected = key.equals(manualOverrideSlotKey);
            RuleTargetTileWidget tile = new RuleTargetTileWidget(
                slot.content(),
                selected,
                () -> {
                    manualOverrideSlotKey = key;
                    preserveScrollOnNextApply = true;
                    requestApplyQuery();
                },
                () -> Tooltip.create()
                        .add(Component.literal(itemName), Tooltip.title)
                        .add(Component.translatable("cirrus.ui.projection.override.target_slot_tip", shortSlot, itemName))
            );
            targetStrip.addWidget(tile);
        }
        boolean recipeSelected = ProjectionOverrideSnapshot.recipeWideKey.equals(manualOverrideSlotKey);
        CirrusButtonWidget recipeTargetBtn = new CirrusButtonWidget(20, 20)
                .icon(CirrusTextures.Icon.Projection.scopeRecipe)
                .selected(() -> recipeSelected)
                .clickSound(true).onPress(() -> {
                    manualOverrideSlotKey = ProjectionOverrideSnapshot.recipeWideKey;
                    preserveScrollOnNextApply = true;
                    requestApplyQuery();
                });
        recipeTargetBtn.useStyle(flexShrink(0));
        recipeTargetBtn.onHoverTooltip(
            (mx, my) -> Tooltip.create()
                    .add(Component.translatable("cirrus.ui.projection.recipe_target"), Tooltip.title)
                    .add(Component.translatable("cirrus.ui.projection.override.target_recipe_tip"))
        );
        targetStrip.addWidget(recipeTargetBtn);
        panel.addWidget(targetStrip);

        // Row 2: Rule action dropdown (with scrollbar & per-option tooltips) + optional numeric value & unit
        WidgetGroup<Widget> ruleRow = new WidgetGroup<>();
        ruleRow.useStyle(flexRow(), alignItemsCenter(), gap(3), heightOf(16), minWidth(0), flexShrink(0));

        CirrusChoiceBoxWidget<ProjectionRuleOverride.Action> actionChoice = new CirrusChoiceBoxWidget<>(72);
        for (ProjectionRuleOverride.Action action : ProjectionRuleOverride.Action.values()) {
            if (action == ProjectionRuleOverride.Action.dismiss) {
                continue;
            }
            actionChoice.option(
                action,
                Component.translatable("cirrus.ui.projection.override.action." + action.name()),
                Component.translatable("cirrus.ui.projection.override.action." + action.name() + ".desc")
            );
        }
        actionChoice.value(manualOverrideAction);
        actionChoice.tooltip(
            () -> Tooltip.create()
                    .add(Component.translatable("cirrus.ui.projection.override.action." + manualOverrideAction.name()), Tooltip.title)
                    .add(Component.translatable("cirrus.ui.projection.override.action." + manualOverrideAction.name() + ".desc"))
        );
        actionChoice.onChanged(next -> {
            manualOverrideAction = next;
            manualOverrideValue = defaultValueForAction(next);
            preserveScrollOnNextApply = true;
            requestApplyQuery();
        });
        actionChoice.useStyle(flexGrow(1), heightOf(16), minWidth(52));
        ruleRow.addWidget(actionChoice);

        if (actionUsesValue(manualOverrideAction)) {
            long maxVal = manualOverrideAction == ProjectionRuleOverride.Action.toolRepair ? 100L : 100_000_000L;
            long clamped = Math.max(1L, Math.min(maxVal, manualOverrideValue));
            manualOverrideValue = clamped;
            String unitKey = actionUnitKey(manualOverrideAction);
            NumberInputWidget numInput = NumberInputWidget.create(clamped)
                    .setRange(1L, maxVal).setScrollStep(1L)
                    .onValueChanged(v -> manualOverrideValue = v);
            numInput.useStyle(sizeOf(42, 16), flexShrink(0));
            numInput.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable(unitKey + "_tip")));
            ruleRow.addWidget(numInput);

            CirrusFittedTextWidget unitLabel = CirrusFittedTextWidget.muted(Component.translatable(unitKey));
            unitLabel.textPadding(1, 0);
            unitLabel.useStyle(heightOf(14), flexShrink(0));
            unitLabel.onHoverTooltip((mx, my) -> Tooltip.create().add(Component.translatable(unitKey + "_tip")));
            ruleRow.addWidget(unitLabel);
        }
        panel.addWidget(ruleRow);

        // Row 3: Clear scoped apply buttons with vector icons & descriptive tooltips
        WidgetGroup<Widget> applyRow = new WidgetGroup<>();
        applyRow.useStyle(flexRow(), alignItemsCenter(), gap(3), heightOf(16), minWidth(0), flexShrink(0));

        ResourceLocation selectedItemId = slotItemIds.get(manualOverrideSlotKey);
        boolean isRecipeTarget = recipeSelected || manualOverrideAction == ProjectionRuleOverride.Action.guaranteedOutput;
        if (!isRecipeTarget && selectedItemId != null) {
            String itemName = displayItemName(selectedItemId);
            CirrusButtonWidget itemSaveBtn = new CirrusButtonWidget(48, 16)
                    .icon(CirrusTextures.Icon.Projection.ruleItem)
                    .label(Component.translatable("cirrus.ui.projection.override.save_item"))
                    .compressLabelToBaseWidth(true)
                    .clickSound(true).onPress(() -> {
                        projectionProfileStore.setItemOverride(
                            selectedItemId,
                            buildManualOverride(manualOverrideAction, manualOverrideValue)
                        );
                        preserveScrollOnNextApply = true;
                        requestApplyQuery();
                    });
            itemSaveBtn.useStyle(flexGrow(1), minWidth(0));
            itemSaveBtn.onHoverTooltip(
                (mx, my) -> Tooltip.create().add(Component.translatable("cirrus.ui.projection.override.save_item_tip", itemName))
            );
            applyRow.addWidget(itemSaveBtn);
        }

        String targetDesc = isRecipeTarget
                ? Component.translatable("cirrus.ui.projection.recipe_target").getString()
                : slotLabels.getOrDefault(manualOverrideSlotKey, manualOverrideSlotKey);
        CirrusButtonWidget slotSaveBtn = new CirrusButtonWidget(48, 16)
                .icon(isRecipeTarget ? CirrusTextures.Icon.Projection.scopeRecipe : CirrusTextures.Icon.Projection.ruleSlot)
                .label(
                    Component.translatable(
                        isRecipeTarget
                                ? "cirrus.ui.projection.override.apply_recipe"
                                : "cirrus.ui.projection.override.save_slot"
                    )
                )
                .compressLabelToBaseWidth(true)
                .clickSound(true).onPress(() -> {
                    String targetKey = isRecipeTarget
                            ? ProjectionOverrideSnapshot.recipeWideKey
                            : manualOverrideSlotKey;
                    projectionProfileStore.setRecipeSlotOverride(
                        systemId,
                        recipeId,
                        targetKey,
                        buildManualOverride(manualOverrideAction, manualOverrideValue)
                    );
                    preserveScrollOnNextApply = true;
                    requestApplyQuery();
                });
        slotSaveBtn.useStyle(flexGrow(1), minWidth(0));
        slotSaveBtn.onHoverTooltip(
            (mx, my) -> Tooltip.create().add(
                isRecipeTarget
                        ? Component.translatable("cirrus.ui.projection.override.apply_recipe_tip")
                        : Component.translatable("cirrus.ui.projection.override.save_slot_tip", targetDesc)
            )
        );
        applyRow.addWidget(slotSaveBtn);
        panel.addWidget(applyRow);
    }

    private static Widget thinDividerWidget() {
        Widget divider = new Widget() {
            @Override
            protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
                canvas.fill(0, 0, Math.max(0, width()), 1, OreUiPaint.cardDivider(CirrusUiTheme.palette(this)));
            }
        };
        divider.useStyle(heightOf(1), widthOf(TaffyDimension.percent(1f)), flexShrink(0));
        return divider;
    }

    private static String candidateUnitKey(HeuristicCandidate.Kind kind) {
        return switch (kind) {
            case poweredTool -> "cirrus.ui.projection.override.unit_fe";
            case toolRepair -> "cirrus.ui.projection.override.unit_pct";
            default -> "cirrus.ui.projection.override.unit_dur";
        };
    }

    private static String actionUnitKey(ProjectionRuleOverride.Action action) {
        return switch (action) {
            case poweredTool -> "cirrus.ui.projection.override.unit_fe";
            case toolRepair -> "cirrus.ui.projection.override.unit_pct";
            default -> "cirrus.ui.projection.override.unit_dur";
        };
    }

    private static final class ConfidencePipWidget extends Widget {
        private final boolean high;

        private ConfidencePipWidget(boolean high) {
            this.high = high;
            useStyle(sizeOf(6, 6), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette p = CirrusUiTheme.palette(this);
            int color = high ? p.diffAdded() : p.costH();
            canvas.fill(0, 0, 6, 6, OreUiPaint.withAlpha(color, 0.30f));
            canvas.fill(1, 1, 4, 4, color);
        }
    }

    private static final class MiniContentSlotWidget extends Widget {
        private final @Nullable RecipeContent content;
        private final int slotDim;

        private MiniContentSlotWidget(@Nullable RecipeContent content, int slotDim, @Nullable Supplier<Tooltip> tip) {
            this.content = content;
            this.slotDim = slotDim;
            useStyle(sizeOf(slotDim, slotDim), flexShrink(0));
            if (tip != null) {
                onHoverTooltip((mx, my) -> tip.get());
            }
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette p = CirrusUiTheme.palette(this);
            OreUiPaint.slot(canvas, 0, 0, slotDim, p);
            boolean rendered = false;
            if (content != null && content != RecipeContent.empty()) {
                int inner = Math.max(10, slotDim - 2);
                int pad = Math.max(1, (slotDim - inner) / 2);
                PresentationContext ctx = PresentationContext.of(
                    DisplaySurface.slotList,
                    PresentationSide.neutral,
                    false,
                    content.amount(),
                    content.chance()
                );
                try {
                    ContentPresentation pres = ContentPresentationRenderer.renderOnCanvas(
                        canvas,
                        content,
                        -1,
                        pad,
                        pad,
                        inner,
                        inner,
                        ctx,
                        hovered(),
                        partialTicks
                    );
                    rendered = pres.surfaceRenderer() != null
                            || pres.hasOverlays()
                            || ExecutionOverlayContentHelper.hasRenderableVisual(content);
                } catch (RuntimeException ignored) {
                    // Headless test fallback
                }
            }
            if (!rendered) {
                var fallbackIcon = CirrusThemeIcons.resolve(CirrusTextures.Icon.Projection.scopeRecipe, this);
                canvas.texture(
                    fallbackIcon,
                    Math.max(1, (slotDim - fallbackIcon.width()) / 2),
                    Math.max(1, (slotDim - fallbackIcon.height()) / 2),
                    fallbackIcon.width(),
                    fallbackIcon.height()
                );
            }
            if (hovered()) {
                canvas.fill(1, 1, Math.max(0, slotDim - 2), Math.max(0, slotDim - 2), OreUiPaint.withAlpha(p.focusRing(), 0.16f));
                canvas.strokeRect(0, 0, slotDim, slotDim, p.focusRing(), 1);
            }
        }
    }

    private static final class RuleTargetTileWidget extends Widget {
        private static final int tileSize = 20;
        private final RecipeContent content;
        private final boolean selected;

        private RuleTargetTileWidget(
            RecipeContent content,
            boolean selected,
            Runnable onSelect,
            Supplier<Tooltip> tip
        ) {
            this.content = content;
            this.selected = selected;
            useStyle(sizeOf(tileSize, tileSize), flexShrink(0));
            onHoverTooltip((mx, my) -> tip.get());
            onMouseClick((input, clickCount, context) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                CirrusUiSound.playClickSound();
                onSelect.run();
                context.consume();
                return EventDispatch.consumed;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette p = CirrusUiTheme.palette(this);
            if (selected) {
                OreUiPaint.selectedToggle(canvas, 0, 0, tileSize, tileSize, p, hovered());
            } else {
                CirrusControlChrome.renderButtonBackground(canvas, this, 0, 0, tileSize, tileSize, false, hovered(), true);
            }
            if (content != RecipeContent.empty()) {
                int yOff = selected ? 3 : 2;
                PresentationContext ctx = PresentationContext.of(
                    DisplaySurface.slotList,
                    PresentationSide.neutral,
                    false,
                    content.amount(),
                    content.chance()
                );
                try {
                    ContentPresentationRenderer.renderOnCanvas(
                        canvas,
                        content,
                        -1,
                        2,
                        yOff,
                        16,
                        16,
                        ctx,
                        hovered(),
                        partialTicks
                    );
                } catch (RuntimeException ignored) {
                    // Headless test fallback
                }
            }
        }
    }

    private long defaultFePerDurability() {
        Object raw = projectionContextValues.get(BuiltinProjectionOptions.fePerDurability.id());
        if (raw instanceof Number number && number.longValue() > 0L) {
            return number.longValue();
        }
        return ProjectionKeys.fePerDurability.defaultValue();
    }

    private ProjectionRuleOverride buildRuleForCandidate(HeuristicCandidate candidate, long value) {
        return switch (candidate.kind()) {
            case durabilityTool -> ProjectionRuleOverride.durabilityTool((int) Math.min(Integer.MAX_VALUE, Math.max(1L, value)));
            case poweredTool -> ProjectionRuleOverride.poweredTool(
                Math.max(1L, value),
                candidate.suggestedSecondaryValue()
            );
            case catalyst -> ProjectionRuleOverride.catalyst();
            case fluidContainer -> ProjectionRuleOverride.fluidContainer();
            case toolRepair -> ProjectionRuleOverride.toolRepair((int) Math.min(100L, Math.max(1L, value)));
            case componentInheritance -> ProjectionRuleOverride.componentInheritance();
            case chanceNormalization -> ProjectionRuleOverride.guaranteedOutput();
        };
    }

    private ProjectionRuleOverride buildManualOverride(ProjectionRuleOverride.Action action, long value) {
        return switch (action) {
            case durabilityTool -> ProjectionRuleOverride.durabilityTool((int) Math.min(Integer.MAX_VALUE, Math.max(1L, value)));
            case poweredTool -> ProjectionRuleOverride.poweredTool(Math.max(1L, value));
            case durabilityToEnergy -> ProjectionRuleOverride.durabilityToEnergy(
                (int) Math.min(Integer.MAX_VALUE, Math.max(1L, value)),
                defaultFePerDurability()
            );
            case catalyst -> ProjectionRuleOverride.catalyst();
            case fluidContainer -> ProjectionRuleOverride.fluidContainer();
            case componentInheritance -> ProjectionRuleOverride.componentInheritance();
            case toolRepair -> ProjectionRuleOverride.toolRepair((int) Math.min(100L, Math.max(1L, value)));
            case guaranteedOutput -> ProjectionRuleOverride.guaranteedOutput();
            case dismiss -> ProjectionRuleOverride.dismiss();
        };
    }

    private static boolean candidateUsesValue(HeuristicCandidate.Kind kind) {
        return kind == HeuristicCandidate.Kind.durabilityTool
                || kind == HeuristicCandidate.Kind.poweredTool
                || kind == HeuristicCandidate.Kind.toolRepair;
    }

    private static boolean actionUsesValue(ProjectionRuleOverride.Action action) {
        return action == ProjectionRuleOverride.Action.durabilityTool
                || action == ProjectionRuleOverride.Action.poweredTool
                || action == ProjectionRuleOverride.Action.durabilityToEnergy
                || action == ProjectionRuleOverride.Action.toolRepair;
    }

    private static long defaultValueForAction(ProjectionRuleOverride.Action action) {
        return switch (action) {
            case durabilityTool, durabilityToEnergy -> 1L;
            case poweredTool -> 100L;
            case toolRepair -> 25L;
            default -> 0L;
        };
    }

    private static String overrideSummary(ProjectionRuleOverride rule) {
        return switch (rule.action()) {
            case durabilityTool -> "-" + rule.value() + " dur";
            case poweredTool -> "-" + rule.value() + " FE";
            case durabilityToEnergy -> "-" + rule.value() + " dur→" + rule.secondaryValue() + " FE";
            case toolRepair -> Component.translatable("cirrus.ui.projection.override.action.toolRepair").getString()
                    + " " + rule.value() + "%";
            default -> Component.translatable("cirrus.ui.projection.override.action." + rule.action().name()).getString();
        };
    }

    private static String formatSlotShort(SlotAddress address) {
        String side = address.channel() == SlotChannel.input
                ? Component.translatable("cirrus.ui.projection.side_in").getString()
                : Component.translatable("cirrus.ui.projection.side_out").getString();
        return side + " " + address.shortLabel();
    }

    private static String formatSlotLabel(SlotAddress address, @Nullable ResourceLocation itemId) {
        String base = formatSlotShort(address);
        if (itemId == null) {
            return base;
        }
        return base + " · " + displayItemName(itemId);
    }

    private static String displayItemName(ResourceLocation itemId) {
        try {
            return BuiltInRegistries.ITEM.get(itemId).getDescription().getString();
        } catch (RuntimeException ignored) {
            return itemId.getPath();
        }
    }

    private static @Nullable ResourceLocation extractSlotItemId(InputContent content) {
        if (content instanceof ToolUsageContent toolUsage) {
            return extractSlotItemId(toolUsage.ingredient());
        }
        if (content instanceof StackContent<?, ?> stackContent
                && stackContent.isItem()
                && stackContent.content().value() instanceof ItemStack stack
                && !stack.isEmpty()) {
            return BuiltInRegistries.ITEM.getKey(stack.getItem());
        }
        return null;
    }

    private void loadProjectionProfileIntoEditor(ProjectionProfile profile) {
        activeProjectionProfileId = profile.id();
        projectionContextValues.clear();
        for (ProjectionPlugin plugin : projectionPlugins) {
            projectionContextValues.put(plugin.id(), profile.isPluginEnabled(plugin));
        }
        for (ProjectionContextOption<?> option : projectionContextOptions) {
            projectionContextValues.put(option.id(), profile.resolveOptionValue(option));
        }
        projectionProfileDirty = false;
    }

    private ProjectionProfile captureCurrentEditorAsProfile(String id, String name) {
        Map<Namespace, Boolean> pluginMap = new LinkedHashMap<>();
        for (ProjectionPlugin plugin : projectionPlugins) {
            boolean enabled = projectionPluginEnabled(plugin);
            if (enabled != plugin.enabledKey().defaultValue()) {
                pluginMap.put(plugin.id(), enabled);
            }
        }
        Map<Namespace, String> optionMap = new LinkedHashMap<>();
        for (ProjectionContextOption<?> option : projectionContextOptions) {
            Object raw = projectionContextValues.get(option.id());
            if (raw != null && !Objects.equals(raw, option.defaultValue())) {
                optionMap.put(option.id(), String.valueOf(raw));
            }
        }
        return new ProjectionProfile(id, name, pluginMap, optionMap);
    }

    private void selectProjectionProfile(String profileId) {
        projectionProfileStore.findProfile(profileId).ifPresent(profile -> {
            loadProjectionProfileIntoEditor(profile);
            preserveScrollOnNextApply = true;
            requestApplyQuery();
        });
    }

    private void saveCurrentProjectionProfile() {
        ProjectionProfile existing = projectionProfileStore.findProfile(activeProjectionProfileId)
                .orElseGet(projectionProfileStore::activeProfile);
        ProjectionProfile updated = captureCurrentEditorAsProfile(existing.id(), existing.name());
        projectionProfileStore.saveProfile(updated);
        projectionProfileDirty = false;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void saveAsNewProjectionProfile() {
        int nextNum = projectionProfileStore.profiles().size();
        String baseName = Component.translatable("cirrus.ui.projection.profile_new_name", nextNum).getString();
        ProjectionProfile template = captureCurrentEditorAsProfile("tmp", baseName);
        ProjectionProfile created = projectionProfileStore.createProfile(baseName, template);
        loadProjectionProfileIntoEditor(created);
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void deleteProjectionProfile(String profileId) {
        if (projectionProfileStore.deleteProfile(profileId)) {
            loadProjectionProfileIntoEditor(projectionProfileStore.activeProfile());
            preserveScrollOnNextApply = true;
            requestApplyQuery();
        }
    }

    private void toggleRecipeDefaultProjectionProfile(Namespace systemId, ResourceLocation recipeId) {
        if (projectionProfileDirty) {
            saveCurrentProjectionProfile();
        }
        String bound = projectionProfileStore.recipeDefaultProfileId(systemId, recipeId).orElse(null);
        if (Objects.equals(bound, activeProjectionProfileId)) {
            projectionProfileStore.bindRecipeDefaultProfile(systemId, recipeId, null);
        } else {
            projectionProfileStore.bindRecipeDefaultProfile(systemId, recipeId, activeProjectionProfileId);
        }
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void toggleSystemDefaultProjectionProfile(Namespace systemId) {
        if (projectionProfileDirty) {
            saveCurrentProjectionProfile();
        }
        String bound = projectionProfileStore.systemDefaultProfileId(systemId).orElse(null);
        if (Objects.equals(bound, activeProjectionProfileId)) {
            projectionProfileStore.bindSystemDefaultProfile(systemId, null);
        } else {
            projectionProfileStore.bindSystemDefaultProfile(systemId, activeProjectionProfileId);
        }
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void setGlobalDefaultProjectionProfile() {
        if (projectionProfileDirty) {
            saveCurrentProjectionProfile();
        }
        projectionProfileStore.setActiveProfile(activeProjectionProfileId);
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private Widget projectionPluginPanel(@Nullable ProjectionResult result, List<ProjectionPlugin> detailPlugins) {
        WidgetGroup<Widget> panel = detailSubPanel(CirrusLangs.Calculator.Database.plugins.component());
        WidgetGroup<Widget> pluginColumn = new WidgetGroup<>();
        pluginColumn.useStyle(flexColumn(), gap(3), minWidth(0));
        for (ProjectionPlugin plugin : detailPlugins) {
            pluginColumn.addWidget(
                projectionPluginRow(
                    plugin,
                    detailPlugins,
                    result == null ? ProjectionResult.PluginSummary.empty(plugin) : result.pluginSummary(plugin)
                )
            );
        }
        panel.addWidget(pluginColumn);
        return panel;
    }

    private Widget projectionConfigurationPanel(
        ProjectionPlugin selected,
        List<ProjectionPlugin> detailPlugins,
        @Nullable RecipeProjection projection
    ) {
        WidgetGroup<Widget> parameters = detailSubPanel(CirrusLangs.Calculator.Database.parameters.component());
        ToIntFunction<CirrusPalette> accent = projectionPluginAccent(selected, detailPlugins);
        parameters.addWidget(new SelectedPluginBannerWidget(Component.translatable(selected.labelKey()), accent));
        List<ProjectionContextOption<?>> options = optionsForPlugin(selected, projection);
        if (options.isEmpty()) {
            parameters.addWidget(
                CirrusWrappedTextWidget.muted(CirrusLangs.Calculator.Database.parametersNone).padding(2).maxLines(2)
            ).useStyle(heightOf(20), minWidth(0));
        } else {
            for (ProjectionContextOption<?> option : options) {
                parameters.addWidget(projectionContextOptionRow(option));
            }
        }
        return parameters;
    }

    private Widget projectionContextOptionRow(ProjectionContextOption<?> option) {
        if (option instanceof BooleanProjectionContextOption booleanOption) {
            Widget row = projectionSwitchRow(
                Component.translatable(booleanOption.labelKey()),
                () -> booleanOption.normalize(projectionContextValues.get(booleanOption.id())),
                enabled -> setProjectionContextValue(booleanOption, enabled),
                () -> projectionContextOptionTooltip(booleanOption)
            );
            row.useStyle(minWidth(0), padding(detailProjectionRowPadding), boxSizingBorderBox());
            return row;
        }
        if (option instanceof LongProjectionContextOption longOption) {
            WidgetGroup<Widget> row = projectionContextBaseRow(longOption);
            NumberInputWidget input = NumberInputWidget
                    .create(longOption.normalize(projectionContextValues.get(longOption.id())))
                    .setRange(longOption.min(), longOption.max()).setScrollStep(longOption.step())
                    .onValueChanged(value -> setProjectionContextValue(longOption, value));
            input.useStyle(sizeOf(48, 14), flexShrink(0));
            input.onHoverTooltip((mouseX, mouseY) -> projectionContextOptionTooltip(longOption));
            row.addWidget(input);
            return row;
        }
        if (option instanceof ChoiceProjectionContextOption<?> choiceOption) {
            return projectionContextChoiceRow(choiceOption);
        }
        return detailKvRow(
            Component.translatable(option.labelKey()),
            Component.literal(String.valueOf(option.defaultValue()))
        );
    }

    private Widget projectionPluginRow(
        ProjectionPlugin plugin,
        List<ProjectionPlugin> detailPlugins,
        ProjectionResult.PluginSummary summary
    ) {
        BooleanSupplier isSelected = () -> Objects.equals(plugin.id(), selectedProjectionPluginId);
        ToIntFunction<CirrusPalette> accent = projectionPluginAccent(plugin, detailPlugins);
        ProjectionPluginRowWidget row = new ProjectionPluginRowWidget(
            isSelected,
            accent,
            () -> selectProjectionPlugin(plugin.id())
        );
        row.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(4),
            minWidth(0),
            minHeight(detailProjectionPluginRowHeight),
            padding(detailProjectionRowPadding, 6),
            boxSizingBorderBox()
        );
        row.onHoverTooltip((mouseX, mouseY) -> projectionPluginTooltip(plugin, summary));

        row.addWidget(new PluginAccentDotWidget(accent, () -> projectionPluginEnabled(plugin)));

        CirrusWrappedTextWidget label = new CirrusWrappedTextWidget(
            Component.translatable(plugin.labelKey()),
            palette -> isSelected.getAsBoolean() ? palette.textPrimary() : palette.textSecondary()
        ).padding(1).maxLines(2);
        label.useStyle(flexGrow(1), minHeight(18), minWidth(0));
        row.addWidget(label);

        int changeCount = summary.totalChangeCount();
        CirrusFittedTextWidget effects = new CirrusFittedTextWidget(
            Component.literal(String.valueOf(changeCount)),
            changeCount == 0 ? CirrusPalette::textMuted : accent
        );
        effects.textPadding(1, 1);
        effects.useStyle(widthOf(18), heightOf(12), flexShrink(0));
        bindThemedSurface(effects, "cirrus-page", CirrusThemeTextures::inset);
        effects.onHoverTooltip((mouseX, mouseY) -> projectionPluginTooltip(plugin, summary));
        row.addWidget(effects);

        Slide toggle = new Slide(
            () -> projectionPluginEnabled(plugin),
            value -> setProjectionPluginEnabled(plugin, value),
            () -> projectionPluginTooltip(plugin, summary)
        );
        toggle.useStyle(sizeOf(20, 13), flexShrink(0));
        row.addWidget(toggle);

        return row;
    }

    /**
     * Selectable OreUI projection plugin row using standard raised-card chrome with a clean
     * highlight border when selected.
     */
    private static final class ProjectionPluginRowWidget extends WidgetGroup<Widget> {
        private final BooleanSupplier selected;

        private ProjectionPluginRowWidget(
            BooleanSupplier selected,
            ToIntFunction<CirrusPalette> accent,
            Runnable onSelect
        ) {
            this.selected = selected;
            setInteractive(true);
            onMouseClick((input, clickCount, ctx) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                onSelect.run();
                CirrusUiSound.playClickSound();
                ctx.consume();
                return EventDispatch.consumed;
            });
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 0 || h <= 0) {
                return;
            }
            CirrusPalette p = CirrusUiTheme.palette(this);
            boolean sel = selected.getAsBoolean();
            boolean hover = hovered();
            if (sel) {
                OreUiPaint.selectedToggle(canvas, 0, 0, w, h, p, hover);
            } else {
                OreUiPaint.raisedButton(canvas, 0, 0, w, h, p, false, hover, false, false);
            }
            super.renderInternal(canvas, mouseX, mouseY, partialTicks);
        }
    }

    private static final class PluginAccentDotWidget extends Widget {
        private final ToIntFunction<CirrusPalette> accent;
        private final BooleanSupplier enabled;

        private PluginAccentDotWidget(ToIntFunction<CirrusPalette> accent, BooleanSupplier enabled) {
            this.accent = accent;
            this.enabled = enabled;
            useStyle(sizeOf(6, 12), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette p = CirrusUiTheme.palette(this);
            int color = enabled.getAsBoolean() ? accent.applyAsInt(p) : p.textDisabled();
            canvas.fill(1, Math.max(0, (height() - 5) / 2), 5, 5, color);
        }
    }

    /**
     * Standard OreUI title band at the top of the Parameters panel showing the active
     * {@link ProjectionPlugin}'s name.
     */
    private static final class SelectedPluginBannerWidget extends Widget {
        private final Component label;

        private SelectedPluginBannerWidget(Component label, ToIntFunction<CirrusPalette> accent) {
            this.label = label;
            useStyle(widthOf(TaffyDimension.percent(1f)), heightOf(18), minWidth(0), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 4 || h <= 4) {
                return;
            }
            CirrusPalette p = CirrusUiTheme.palette(this);
            OreUiPaint.headerBand(canvas, 0, 0, w, h, p, false);
            ChromeText.drawFitted(
                canvas,
                label,
                6,
                ChromeText.centeredY(0, h, canvas),
                Math.max(16, w - 12),
                p.textPrimary()
            );
        }
    }

    private Widget projectionSwitchRow(
        Component label,
        BooleanSupplier value,
        Consumer<Boolean> setter,
        Supplier<Tooltip> tooltipSupplier
    ) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(6),
            minHeight(detailContextRowHeight),
            minWidth(0),
            overflow(Overflow.HIDDEN)
        );
        Supplier<Tooltip> tooltip = tooltipSupplier == null ? () -> Tooltip.create() : tooltipSupplier;
        CirrusWrappedTextWidget rowLabel = CirrusWrappedTextWidget.primary(label).padding(1).maxLines(2);
        rowLabel.useStyle(flexGrow(1), minWidth(0), heightOf(22));
        rowLabel.onHoverTooltip((mouseX, mouseY) -> tooltip.get());
        row.addWidget(rowLabel);

        Slide toggle = new Slide(value == null ? () -> false : value, setter == null ? ignored -> {} : setter, tooltip);
        toggle.useStyle(sizeOf(20, 13), flexShrink(0));
        row.addWidget(toggle);
        row.onHoverTooltip((mouseX, mouseY) -> tooltip.get());
        return row;
    }

    private WidgetGroup<Widget> detailSubPanel(Component title) {
        WidgetGroup<Widget> panel = new WidgetGroup<>();
        panel.useStyle(flexColumn(), gap(4), padding(5), minWidth(0));
        bindThemedSurface(panel, "cirrus-card", CirrusThemeTextures::cardSurface);
        panel.addWidget(sectionCaption(title));
        return panel;
    }

    private Widget effectSummaryStrip(int inputCount, int outputCount, int metaCount) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(flexRow(), alignItemsCenter(), gap(6), minWidth(0), heightOf(18));
        row.addWidget(
            detailTinyMetric(
                CirrusLangs.Calculator.Database.effectInputChanges.component(inputCount),
                inputCount > 0 ? CirrusPalette::focusRing : CirrusPalette::textMuted
            )
        );
        row.addWidget(
            detailTinyMetric(
                CirrusLangs.Calculator.Database.effectOutputChanges.component(outputCount),
                outputCount > 0 ? CirrusPalette::costS : CirrusPalette::textMuted
            )
        );
        if (metaCount > 0) {
            row.addWidget(
                detailTinyMetric(
                    Component.literal(metaCount + " meta"),
                    CirrusPalette::costC
                )
            );
        }
        return row;
    }

    private Widget detailTinyMetric(Component label, ToIntFunction<CirrusPalette> color) {
        CirrusFittedTextWidget widget = new CirrusFittedTextWidget(label, color)
                .align(CirrusFittedTextWidget.Align.center);
        widget.textPadding(6, 1);
        widget.useStyle(heightOf(15), minWidth(116), flexShrink(0));
        bindThemedSurface(widget, "cirrus-page", CirrusThemeTextures::inset);
        return widget;
    }

    private Widget sectionCaption(Component label) {
        CirrusFittedTextWidget caption = CirrusFittedTextWidget.muted(label);
        caption.textPadding(2, 1);
        caption.useStyle(heightOf(11), minWidth(0));
        return caption;
    }

    private CirrusCardWidget detailCard() {
        CirrusCardWidget card = new CirrusCardWidget();
        card.useStyle(padding(detailCardPadding), widthOf(TaffyDimension.percent(1f)), minWidth(0), flexShrink(0));
        return card;
    }

    private CirrusCardWidget detailCard(Component title) {
        CirrusCardWidget card = new CirrusCardWidget(title);
        card.useStyle(padding(detailCardPadding), widthOf(TaffyDimension.percent(1f)), minWidth(0), flexShrink(0));
        return card;
    }

    private Widget detailKvRow(Component key, Component value) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(flexRow(), alignItemsCenter(), gap(4), heightOf(detailKvHeight), minWidth(0));
        CirrusFittedTextWidget keyWidget = CirrusFittedTextWidget.muted(key);
        keyWidget.textPadding(2, 1);
        keyWidget.useStyle(widthOf(detailKvKeyWidth), heightOf(detailKvHeight), flexShrink(0));
        row.addWidget(keyWidget);
        CirrusFittedTextWidget valueWidget = CirrusFittedTextWidget.primary(value);
        valueWidget.textPadding(1, 2);
        valueWidget.useStyle(flexGrow(1), heightOf(detailKvHeight), minWidth(0));
        row.addWidget(valueWidget);
        return row;
    }

    private CirrusButtonWidget backButton(Runnable action) {
        return new CirrusButtonWidget(detailIconButtonSize, detailIconButtonSize)
                .icon(CirrusTextures.Icon.Small.arrowLeft, CirrusTextures.Icon.Small.arrowLeftSelected)
                .tooltip(this::allResultsTooltip).clickSound(true).onPress(action);
    }

    private WidgetGroup<Widget> projectionContextBaseRow(ProjectionContextOption<?> option) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(6),
            minHeight(detailContextRowHeight),
            minWidth(0),
            padding(detailProjectionRowPadding),
            boxSizingBorderBox()
        );
        row.onHoverTooltip((mouseX, mouseY) -> projectionContextOptionTooltip(option));
        CirrusWrappedTextWidget label = CirrusWrappedTextWidget.primary(Component.translatable(option.labelKey()))
                .padding(1).maxLines(2);
        label.useStyle(flexGrow(1), heightOf(22), minWidth(0));
        row.addWidget(label);
        return row;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Widget projectionContextChoiceRow(ChoiceProjectionContextOption<?> option) {
        ChoiceProjectionContextOption rawOption = option;
        WidgetGroup<Widget> row = projectionContextBaseRow(option);
        CirrusChoiceBoxWidget<Object> choice = new CirrusChoiceBoxWidget<>(82);
        for (Object rawChoice : rawOption.choices()) {
            ProjectionContextChoice contextChoice = (ProjectionContextChoice) rawChoice;
            choice.option(contextChoice.value(), Component.translatable(contextChoice.labelKey()));
        }
        choice.value(rawOption.normalize(projectionContextValues.get(rawOption.id())));
        choice.tooltip(() -> projectionContextOptionTooltip(option));
        choice.onChanged(value -> setProjectionContextValue(rawOption, value));
        choice.useStyle(sizeOf(82, controlHeight), flexShrink(0));
        row.addWidget(choice);
        return row;
    }

    private <T> void setProjectionContextValue(ProjectionContextOption<T> option, T value) {
        projectionContextValues.put(option.id(), option.normalize(value));
        projectionProfileDirty = true;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void setProjectionEffectsMerged(boolean merged) {
        if (projectionEffectsMerged == merged) {
            return;
        }
        projectionEffectsMerged = merged;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private boolean projectionPluginEnabled(ProjectionPlugin plugin) {
        Object value = projectionContextValues.get(plugin.id());
        return value instanceof Boolean enabled ? enabled : plugin.enabledKey().defaultValue();
    }

    private void setProjectionPluginEnabled(ProjectionPlugin plugin, boolean enabled) {
        projectionContextValues.put(plugin.id(), enabled);
        projectionProfileDirty = true;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void selectProjectionDiffScope(@Nullable Namespace pluginId) {
        if (pluginId == null) {
            selectAllProjectionChanges();
        } else {
            selectProjectionPlugin(pluginId);
        }
    }

    private void selectAllProjectionChanges() {
        projectionDiffShowAll = true;
        preserveScrollOnNextApply = true;
        requestApplyQuery();
    }

    private void selectProjectionPlugin(Namespace pluginId) {
        for (ProjectionPlugin plugin : projectionPlugins) {
            if (plugin.id().equals(pluginId)) {
                selectedProjectionPluginId = pluginId;
                projectionDiffShowAll = false;
                preserveScrollOnNextApply = true;
                requestApplyQuery();
                return;
            }
        }
    }

    private @Nullable ProjectionPlugin selectedProjectionPlugin() {
        return selectedProjectionPlugin(projectionPlugins);
    }

    private @Nullable ProjectionPlugin selectedProjectionPlugin(List<ProjectionPlugin> candidates) {
        if (selectedProjectionPluginId != null) {
            for (ProjectionPlugin plugin : candidates) {
                if (plugin.id().equals(selectedProjectionPluginId)) {
                    return plugin;
                }
            }
        }
        return candidates.isEmpty() ? null : candidates.getFirst();
    }

    private void ensureSelectedProjectionPlugin(
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result,
        List<ProjectionPlugin> detailPlugins
    ) {
        if (detailPlugins.isEmpty()) {
            selectedProjectionPluginId = null;
            return;
        }
        if (selectedProjectionPluginId != null && containsPlugin(detailPlugins, selectedProjectionPluginId)) {
            return;
        }
        if (result != null) {
            for (PipelineStepTrace step : result.steps()) {
                if (!step.hasChanges()) {
                    continue;
                }
                ProjectionPlugin effectPlugin = step.plugin();
                for (ProjectionPlugin plugin : detailPlugins) {
                    if (plugin.id().equals(effectPlugin.id())) {
                        selectedProjectionPluginId = plugin.id();
                        return;
                    }
                }
            }
        }
        for (ProjectionPlugin plugin : detailPlugins) {
            if (!optionsForPlugin(plugin, projection).isEmpty()) {
                selectedProjectionPluginId = plugin.id();
                return;
            }
        }
        selectedProjectionPluginId = detailPlugins.getFirst().id();
    }

    private @Nullable ProjectionPlugin projectionPluginById(Namespace id) {
        for (ProjectionPlugin plugin : projectionPlugins) {
            if (plugin.id().equals(id)) {
                return plugin;
            }
        }
        return null;
    }

    private static boolean containsPlugin(List<ProjectionPlugin> plugins, Namespace id) {
        for (ProjectionPlugin plugin : plugins) {
            if (plugin.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private List<ProjectionContextOption<?>> optionsForPlugin(ProjectionPlugin plugin) {
        ArrayList<ProjectionContextOption<?>> out = new ArrayList<>();
        for (ProjectionContextOption<?> option : projectionContextOptions) {
            if (option.plugin().id().equals(plugin.id())) {
                out.add(option);
            }
        }
        return List.copyOf(out);
    }

    private List<ProjectionContextOption<?>> optionsForPlugin(
        ProjectionPlugin plugin,
        @Nullable RecipeProjection projection
    ) {
        if (projection == null) {
            return List.of();
        }
        return visibleProjectionOptionsByPlugin.getOrDefault(plugin.id(), List.of());
    }

    private Map<Namespace, List<ProjectionContextOption<?>>> relevantProjectionOptionsByPlugin(
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result
    ) {
        if (projection == null || projectionPlugins.isEmpty()) {
            return Map.of();
        }
        Map<Namespace, Set<ExecutionContextKey<?>>> watchedByPlugin = watchedKeysByPlugin(projection, result);
        LinkedHashMap<Namespace, List<ProjectionContextOption<?>>> out = new LinkedHashMap<>();
        for (ProjectionPlugin plugin : projectionPlugins) {
            Set<ExecutionContextKey<?>> watched = watchedByPlugin.get(plugin.id());
            if (watched == null) {
                continue;
            }
            ArrayList<ProjectionContextOption<?>> relevantOptions = new ArrayList<>();
            for (ProjectionContextOption<?> option : optionsForPlugin(plugin)) {
                if (watched.contains(option.key())) {
                    relevantOptions.add(option);
                }
            }
            out.put(plugin.id(), List.copyOf(relevantOptions));
        }
        return Map.copyOf(out);
    }

    private List<ProjectionPlugin> relevantProjectionPlugins(
        @Nullable RecipeProjection projection,
        @Nullable ProjectionResult result
    ) {
        if (projection == null || projectionPlugins.isEmpty()) {
            return List.of();
        }
        Map<Namespace, Set<ExecutionContextKey<?>>> watchedByPlugin = watchedKeysByPlugin(projection, result);
        ArrayList<ProjectionPlugin> out = new ArrayList<>();
        for (ProjectionPlugin plugin : projectionPlugins) {
            boolean hasChanges = result != null && result.pluginSummary(plugin).hasChanges();
            boolean hasRelevantOptions = !visibleProjectionOptionsByPlugin.getOrDefault(plugin.id(), List.of()).isEmpty();
            boolean disabledApplicable = !projectionPluginEnabled(plugin) && watchedByPlugin.containsKey(plugin.id());
            if (hasChanges || hasRelevantOptions || disabledApplicable) {
                out.add(plugin);
            }
        }
        return List.copyOf(out);
    }

    private Map<Namespace, Set<ExecutionContextKey<?>>> watchedKeysByPlugin(
        RecipeProjection projection,
        @Nullable ProjectionResult result
    ) {
        LinkedHashMap<Namespace, Set<ExecutionContextKey<?>>> byPlugin = new LinkedHashMap<>();
        try {
            List<ProjectionEffect> applicable = ProjectionPipeline.fromRegistry()
                    .applicableEffects(projectionContext(), projection, true);
            for (ProjectionEffect effect : applicable) {
                byPlugin.computeIfAbsent(effect.plugin().id(), ignored -> new LinkedHashSet<>())
                        .addAll(effect.watchedContextKeys());
            }
        } catch (RuntimeException ignored) {
            // Fall back to executed steps if pipeline introspection fails.
        }
        if (result != null) {
            for (PipelineStepTrace step : result.steps()) {
                byPlugin.computeIfAbsent(step.plugin().id(), ignored -> new LinkedHashSet<>());
            }
        }
        return byPlugin;
    }

    private Tooltip projectionContextOptionTooltip(ProjectionContextOption<?> option) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(Component.translatable(option.labelKey()), Tooltip.title);
        if (!option.descriptionKey().isBlank()) {
            tooltip.add(Component.translatable(option.descriptionKey()));
        }
        if (option instanceof BooleanProjectionContextOption booleanOption) {
            boolean enabled = booleanOption.normalize(projectionContextValues.get(booleanOption.id()));
            tooltip.add(
                CirrusLangs.Calculator.Settings.switchState.component(
                    (enabled ? CirrusLangs.Calculator.Settings.switchOn : CirrusLangs.Calculator.Settings.switchOff)
                            .string()
                )
            );
        }
        return tooltip;
    }

    private Tooltip projectionPluginTooltip(ProjectionPlugin plugin, ProjectionResult.PluginSummary summary) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(Component.translatable(plugin.labelKey()), Tooltip.title);
        if (!plugin.descriptionKey().isBlank()) {
            tooltip.add(Component.translatable(plugin.descriptionKey()));
        }
        tooltip.add(
            CirrusLangs.Calculator.Settings.switchState.component(
                (projectionPluginEnabled(plugin)
                        ? CirrusLangs.Calculator.Settings.switchOn
                        : CirrusLangs.Calculator.Settings.switchOff).string()
            )
        );
        tooltip.add(CirrusLangs.Calculator.Database.pluginEffects.component(summary.totalChangeCount()));
        tooltip.add(CirrusLangs.Calculator.Database.effectInputChanges.component(summary.inputChangeCount()));
        tooltip.add(CirrusLangs.Calculator.Database.effectOutputChanges.component(summary.outputChangeCount()));
        return tooltip;
    }

    public CustomRecipeDatabase activeDatabase() {
        return workspace.activeDatabase();
    }

    public void selectDatabase(String id) {
        if (id == null || id.isBlank() || id.equals(activeDatabaseId)) {
            return;
        }
        setActiveDatabase(id);
    }

    private Component systemDisplayTitle(Namespace source) {
        for (RecipeSystem<?> sys : systems) {
            if (sys.systemId().equals(source)) {
                return sys.displayName();
            }
        }
        return Component.literal(source.path());
    }

    private int systemRecipeCount(Namespace source) {
        if (systemCatalogIndex != null) {
            int count = 0;
            for (RecipeDatabaseRecord rec : systemCatalogIndex.records()) {
                if (rec.recipe().systemId().equals(source)) {
                    count++;
                }
            }
            if (count > 0) {
                return count;
            }
        }
        for (RecipeSystem<?> sys : systems) {
            if (sys.systemId().equals(source)) {
                try {
                    return sys.allRecipes().size();
                } catch (RuntimeException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    private void setSourceFilterMode(SourceFilterMode mode) {
        if (this.sourceFilterMode == mode) {
            return;
        }
        this.sourceFilterMode = mode;
        rememberScrollPosition();
        requestApplyQueryWithSavedScroll();
    }

    private void addSourceOverviewPage() {
        visibleResultCount = 0;
        visibleSystemRecipeSelectionCount = 0;
        visibleRecipeDetailEffectCount = 0;
        visibleRecipeDetailPluginCount = 0;
        visibleRecipeDetailSectionCount = 0;
        if (!databaseScopedIndex || systems.isEmpty()) {
            addStatus(CirrusLangs.Calculator.Database.empty.component(), CirrusPalette::textMuted);
            return;
        }
        CirrusSectionWidget section = resultSection(CirrusLangs.Calculator.Database.sources.component());
        results.addWidget(section);
        section.body()
                .useStyle(flexColumn(), gap(4), padding(sourceSectionBodyPadding), minWidth(0), boxSizingBorderBox());
        bindThemedSurface(section.body(), "cirrus-section-flat", CirrusThemeTextures::flat);
        WidgetGroup<Widget> header = new WidgetGroup<>();
        header.useStyle(flexRow(), alignItemsCenter(), gap(4), minWidth(0));
        CirrusButtonWidget back = backButton(this::leaveSourcesPage);
        back.useStyle(sizeOf(detailIconButtonSize, detailIconButtonSize), flexShrink(0));
        header.addWidget(back);
        CirrusFittedTextWidget active = CirrusFittedTextWidget.muted(
            CirrusLangs.Calculator.Database.active.component(displayName(workspace.activeDatabase()).getString())
        ).textPadding(2, 1);
        active.useStyle(flexGrow(1), heightOf(12), minWidth(0));
        header.addWidget(active);

        CirrusButtonWidget filterAll = new CirrusButtonWidget(34, 15)
                .label(Component.translatable("cirrus.ui.workbench.database.sources_filter_all"))
                .selected(() -> sourceFilterMode == SourceFilterMode.all)
                .clickSound(true)
                .onPress(() -> setSourceFilterMode(SourceFilterMode.all));
        filterAll.useStyle(flexShrink(0));
        header.addWidget(filterAll);

        CirrusButtonWidget filterEnabled = new CirrusButtonWidget(42, 15)
                .label(Component.translatable("cirrus.ui.workbench.database.sources_filter_enabled"))
                .selected(() -> sourceFilterMode == SourceFilterMode.enabled)
                .clickSound(true)
                .onPress(() -> setSourceFilterMode(SourceFilterMode.enabled));
        filterEnabled.useStyle(flexShrink(0));
        header.addWidget(filterEnabled);

        CirrusButtonWidget filterDisabled = new CirrusButtonWidget(42, 15)
                .label(Component.translatable("cirrus.ui.workbench.database.sources_filter_disabled"))
                .selected(() -> sourceFilterMode == SourceFilterMode.disabled)
                .clickSound(true)
                .onPress(() -> setSourceFilterMode(SourceFilterMode.disabled));
        filterDisabled.useStyle(flexShrink(0));
        header.addWidget(filterDisabled);

        section.body().addWidget(header);
        VirtualizedSourceGroupsWidget groups = new VirtualizedSourceGroupsWidget(
            groupedSourcesByRoot(searchBox.text())
        );
        groups.useStyle(widthOf(TaffyDimension.percent(1f)), minWidth(0), flexShrink(0));
        section.body().addWidget(groups);
    }

    private Map<String, List<Namespace>> groupedSourcesByRoot() {
        return groupedSourcesByRoot("");
    }

    private Map<String, List<Namespace>> groupedSourcesByRoot(String query) {
        LinkedHashMap<String, List<Namespace>> groups = new LinkedHashMap<>();
        String[] tokens = systemQueryTokens(query);
        CustomRecipeDatabase activeDb = workspace.activeDatabase();
        for (RecipeSystem<?> system : sortedSystems()) {
            Namespace source = system.systemId();
            boolean enabled = activeDb.sourceEnabled(source);
            if (sourceFilterMode == SourceFilterMode.enabled && !enabled) {
                continue;
            }
            if (sourceFilterMode == SourceFilterMode.disabled && enabled) {
                continue;
            }
            if (!matchesSystemQuery(system, tokens)) {
                continue;
            }
            groups.computeIfAbsent(source.root(), ignored -> new ArrayList<>()).add(source);
        }
        return groups;
    }

    private static String[] systemQueryTokens(String query) {
        if (query == null || query.isBlank()) {
            return new String[0];
        }
        String[] raw = query.toLowerCase(Locale.ROOT).split("\\s+");
        ArrayList<String> tokens = new ArrayList<>(raw.length);
        for (String token : raw) {
            String normalized = normalizeSystemQueryToken(token);
            if (!normalized.isBlank()) {
                tokens.add(normalized);
            }
        }
        return tokens.toArray(String[]::new);
    }

    private static String normalizeSystemQueryToken(String token) {
        if (token == null || token.isBlank()) {
            return "";
        }
        String value = token.strip().toLowerCase(Locale.ROOT);
        if (value.startsWith("-") || value.startsWith("!")) {
            value = value.substring(1);
        }
        int colon = value.indexOf(':');
        if (colon >= 0 && colon + 1 < value.length()) {
            value = value.substring(colon + 1);
        } else if (!value.isEmpty() && "@$#&%".indexOf(value.charAt(0)) >= 0) {
            value = value.substring(1);
        }
        return value;
    }

    private static boolean matchesSystemQuery(RecipeSystem<?> system, String[] tokens) {
        if (tokens.length == 0) {
            return true;
        }
        Namespace source = system.systemId();
        String full = source.toString().toLowerCase(Locale.ROOT);
        String root = source.root().toLowerCase(Locale.ROOT);
        String path = source.path().toLowerCase(Locale.ROOT);
        String display = system.displayName().getString().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (token.isBlank()) {
                continue;
            }
            if (!full.contains(token) && !root.contains(token) && !path.contains(token) && !display.contains(token)) {
                return false;
            }
        }
        return true;
    }

    private static int systemSourceRowWidth(Namespace source) {
        int pathWidth = estimatedNamespaceTextWidth(source.path())
                + systemSourceLabelPaddingLeft
                + systemSourceLabelPaddingRight
                + systemSourceRowPadding * 2;
        int controlsWidth = estimatedNamespaceTextWidth(source.root())
                + systemSourceLabelPaddingLeft
                + 1
                + CirrusCheckboxWidget.defaultSize()
                + 16
                + 2 * 2
                + systemSourceRowPadding * 2;
        return Math.clamp(Math.max(pathWidth, controlsWidth), systemSourceRowMinWidth, systemSourceRowMaxWidth);
    }

    private static int estimatedNamespaceTextWidth(String value) {
        return value == null ? 0 : value.length() * 6;
    }

    final class VirtualizedSourceGroupsWidget extends WidgetGroup<Widget> {
        private static final int groupGap = 6;
        private static final int headerGap = 2;
        private static final int sourceRowGap = systemSourceGridGap;
        private static final int sourceRowInnerPadding = 3;
        private static final int groupHeaderPadding = 3;
        private static final int groupBulkButtonWidth = 18;
        private static final int groupBulkButtonHeight = 14;
        private static final int groupToggleWidth = 18;
        private static final int groupToggleHeight = 14;
        private static final int openButtonWidth = 16;
        private static final int openButtonHeight = 14;
        private final List<SourceGroupData> groups;
        private final LinkedHashSet<String> collapsedGroups = new LinkedHashSet<>();

        private VirtualizedSourceGroupsWidget(Map<String, List<Namespace>> groupedSources) {
            ArrayList<SourceGroupData> out = new ArrayList<>(groupedSources.size());
            for (Map.Entry<String, List<Namespace>> entry : groupedSources.entrySet()) {
                out.add(new SourceGroupData(entry.getKey(), List.copyOf(entry.getValue())));
            }
            this.groups = List.copyOf(out);
            this.collapsedGroups.addAll(viewStateStore.collapsedSourceGroups());
            useStyle(
                flexColumn(),
                gap(groupGap),
                minWidth(0),
                padding(systemSourceGroupPadding),
                boxSizingBorderBox(),
                flexShrink(0)
            );
            rebuild();
        }

        private void rebuild() {
            clear();
            for (SourceGroupData group : groups) {
                addWidget(createGroupWidget(group));
            }
        }

        private WidgetGroup<Widget> createGroupWidget(SourceGroupData group) {
            WidgetGroup<Widget> container = new WidgetGroup<>();
            container.useStyle(flexColumn(), gap(headerGap), minWidth(0), flexShrink(0));
            container.addWidget(createGroupHeader(group));

            WidgetGroup<Widget> rows = new WidgetGroup<>();
            rows.useStyle(flexColumn(), gap(sourceRowGap), minWidth(0), flexShrink(0));
            if (collapsedGroups.contains(group.root())) {
                rows.useStyle(displayNone());
                rows.setVisible(false).setActive(false).setInteractive(false);
            }
            for (Namespace source : group.sources()) {
                rows.addWidget(createSourceRow(source));
            }
            container.addWidget(rows);
            return container;
        }

        private CirrusRowWidget createGroupHeader(SourceGroupData group) {
            CirrusRowWidget header = CirrusRowWidget.flat(systemSourceGroupHeaderHeight, 4);
            header.useStyle(
                widthOf(TaffyDimension.percent(1f)),
                heightOf(systemSourceGroupHeaderHeight),
                minWidth(0),
                padding(groupHeaderPadding),
                boxSizingBorderBox(),
                flexShrink(0)
            );
            CirrusFittedTextWidget title = CirrusFittedTextWidget.primary(Component.literal(group.root()));
            title.textPadding(1, 1);
            title.useStyle(flexGrow(1), heightOf(10), minWidth(0));
            header.addWidget(title);

            CirrusFittedTextWidget count = CirrusFittedTextWidget
                    .muted(Component.literal(String.valueOf(group.sources().size())));
            count.textPadding(1, 1);
            count.useStyle(flexShrink(0), heightOf(10), minWidth(0));
            header.addWidget(count);

            CirrusButtonWidget bulk = new CirrusButtonWidget(groupBulkButtonWidth, groupBulkButtonHeight)
                    .iconSupplier(
                        () -> sourceGroupAllEnabled(group.sources())
                                ? CirrusTextures.Icon.delete
                                : CirrusTextures.Icon.Small.plus
                    ).tooltip(() -> sourceGroupBulkTooltip(group.root(), group.sources())).clickSound(true)
                    .onPress(() -> toggleSystemSourceGroup(group.root()));
            bulk.useStyle(sizeOf(groupBulkButtonWidth, groupBulkButtonHeight), flexShrink(0));
            header.addWidget(bulk);

            CirrusButtonWidget toggle = new CirrusButtonWidget(groupToggleWidth, groupToggleHeight)
                    .iconSupplier(
                        () -> collapsedGroups.contains(group.root())
                                ? CirrusTextures.Icon.Small.arrowRight
                                : CirrusTextures.Icon.arrowDown
                    ).tooltip(() -> sourceGroupTooltip(group.root(), group.sources())).clickSound(true)
                    .onPress(() -> toggleSourceGroupCollapsed(group.root()));
            toggle.useStyle(sizeOf(groupToggleWidth, groupToggleHeight), flexShrink(0));
            header.addWidget(toggle);
            return header;
        }

        private CirrusRowWidget createSourceRow(Namespace source) {
            CirrusRowWidget row = CirrusRowWidget.selectable(systemSourceControlHeight, 4);
            row.useStyle(
                widthOf(TaffyDimension.percent(1f)),
                heightOf(systemSourceControlHeight),
                minWidth(0),
                padding(sourceRowInnerPadding),
                boxSizingBorderBox(),
                flexShrink(0)
            );
            row.selected(() -> workspace.activeDatabase().sourceEnabled(source));
            row.onPress(ignored -> toggleSystemSource(source));

            WidgetGroup<Widget> labels = new WidgetGroup<>();
            labels.useStyle(flexColumn(), gap(0), flexGrow(1), minWidth(0));

            CirrusFittedTextWidget path = CirrusFittedTextWidget.primary(systemDisplayTitle(source));
            path.textPadding(1, 1);
            path.useStyle(heightOf(11), minWidth(0));
            labels.addWidget(path);

            int recipeCount = systemRecipeCount(source);
            CirrusFittedTextWidget root = CirrusFittedTextWidget.muted(
                Component.translatable("cirrus.ui.workbench.database.source_row_meta", source.toString(), recipeCount)
            );
            root.textPadding(1, 1);
            root.useStyle(heightOf(10), minWidth(0));
            labels.addWidget(root);
            row.addWidget(labels);

            CirrusCheckboxWidget checkbox = new CirrusCheckboxWidget(
                () -> workspace.activeDatabase().sourceEnabled(source),
                selected -> setSystemSourceEnabled(source, selected)
            );
            checkbox.useStyle(
                sizeOf(CirrusCheckboxWidget.defaultSize(), CirrusCheckboxWidget.defaultSize()),
                flexShrink(0)
            );
            row.addWidget(checkbox);

            CirrusButtonWidget open = new CirrusButtonWidget(openButtonWidth, openButtonHeight)
                    .icon(CirrusTextures.Icon.Small.arrowRight, CirrusTextures.Icon.Small.arrowRightSelected)
                    .tooltip(() -> sourceRecipePageTooltip(source)).clickSound(true)
                    .onPress(() -> openSystemRecipeSource(source));
            open.useStyle(sizeOf(openButtonWidth, openButtonHeight), flexShrink(0));
            row.addWidget(open);
            return row;
        }

        public int debugGroupCount() {
            return groups.size();
        }

        public int debugSourceCount() {
            int count = 0;
            for (SourceGroupData group : groups) {
                count += group.sources().size();
            }
            return count;
        }

        public int debugContentHeight() {
            return contentHeight();
        }

        void debugSetSize(int width, int height) {
            setSize(width, height);
            rebuild();
        }

        private int contentHeight() {
            int total = 0;
            for (SourceGroupData group : groups) {
                if (total > 0) {
                    total += groupGap;
                }
                total += systemSourceGroupHeaderHeight + headerGap;
                if (!collapsedGroups.contains(group.root())) {
                    int sourceCount = group.sources().size();
                    if (sourceCount > 0) {
                        total += sourceCount * systemSourceControlHeight + Math.max(0, sourceCount - 1) * sourceRowGap;
                    }
                }
            }
            return total + systemSourceGroupPadding * 2;
        }

        private Tooltip sourceGroupTooltip(String root, List<Namespace> sources) {
            Tooltip tooltip = Tooltip.create();
            tooltip.add(ExecutionOverlayUi.tooltipTitleText(root));
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourcesDesc));
            tooltip.add(
                ExecutionOverlayUi.tooltipAccentText(
                    ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.active, String.valueOf(sources.size()))
                )
            );
            return tooltip;
        }

        private Tooltip sourceGroupBulkTooltip(String root, List<Namespace> sources) {
            boolean allEnabled = sourceGroupAllEnabled(sources);
            Tooltip tooltip = Tooltip.create();
            tooltip.add(
                ExecutionOverlayUi.tooltipTitle(
                    allEnabled ? CirrusLangs.Calculator.Database.bulkClear : CirrusLangs.Calculator.Database.bulkSelect
                )
            );
            tooltip.add(
                ExecutionOverlayUi.tooltipBody(
                    allEnabled
                            ? CirrusLangs.Calculator.Database.bulkClearDesc
                            : CirrusLangs.Calculator.Database.bulkSelectDesc
                )
            );
            tooltip.add(ExecutionOverlayUi.tooltipAccentText(root));
            return tooltip;
        }

        private boolean sourceGroupAllEnabled(List<Namespace> sources) {
            if (sources.isEmpty()) {
                return false;
            }
            CustomRecipeDatabase active = workspace.activeDatabase();
            for (Namespace source : sources) {
                if (!active.sourceEnabled(source)) {
                    return false;
                }
            }
            return true;
        }

        private void toggleSourceGroupCollapsed(String root) {
            boolean nowCollapsed;
            if (collapsedGroups.remove(root)) {
                nowCollapsed = false;
            } else {
                collapsedGroups.add(root);
                nowCollapsed = true;
            }
            viewStateStore.setSourceGroupCollapsed(root, nowCollapsed);
            rememberScrollPosition();
            requestApplyQueryWithSavedScroll();
        }

        private record SourceGroupData(String root, List<Namespace> sources) {}
    }

    private void addSystemRecipeSourcePage(Namespace source) {
        visibleResultCount = 0;
        visibleSystemRecipeSelectionCount = 0;
        systemRecipeDragSelection = null;
        systemRecipeDragged = false;
        if (!databaseScopedIndex) {
            visibleSystemRecipeSelectionCount = 0;
            return;
        }

        List<SystemRecipeSelection> selections;
        try {
            selections = systemRecipeSelections(source);
        } catch (SearchParseException ex) {
            addStatus(CirrusLangs.Calculator.Database.invalidQuery.component(), CirrusPalette::ruleHardBan);
            return;
        }

        CirrusSectionWidget section = resultSection(systemDisplayTitle(source));
        results.addWidget(section);
        section.body().useStyle(flexColumn(), gap(2), minWidth(0));

        WidgetGroup<Widget> header = new WidgetGroup<>();
        header.useStyle(flexRow(), gap(3), minWidth(0), alignItemsCenter());
        CirrusButtonWidget back = backButton(this::leaveSystemRecipeSource);
        back.useStyle(sizeOf(detailIconButtonSize, detailIconButtonSize), flexShrink(0));
        header.addWidget(back);
        header.addWidget(new Widget().useStyle(flexGrow(1), minWidth(0)));
        header.addWidget(systemRecipeBulkButton(selections, true));
        header.addWidget(systemRecipeBulkButton(selections, false));
        section.body().addWidget(header);

        visibleSystemRecipeSelectionCount = selections.size();
        if (selections.isEmpty()) {
            section.body().addWidget(CirrusText.muted(CirrusLangs.Calculator.Database.empty.component()));
            return;
        }
        SystemRecipeSelectionListWidget list = new SystemRecipeSelectionListWidget(selections);
        list.useStyle(
            widthOf(TaffyDimension.percent(1f)),
            heightOf(systemRecipeSelectionListHeight(selections.size())),
            minWidth(0),
            flexShrink(0)
        );
        section.body().addWidget(list);
    }

    private CirrusButtonWidget systemRecipeBulkButton(List<SystemRecipeSelection> selections, boolean selected) {
        CirrusButtonWidget button = new CirrusButtonWidget(systemRecipeActionButtonWidth, controlHeight)
                .icon(
                    selected ? CirrusTextures.Icon.Small.plus : CirrusTextures.Icon.delete,
                    selected ? CirrusTextures.Icon.Small.plusSelected : CirrusTextures.Icon.deleteSelected
                ).tooltip(() -> systemRecipeBulkTooltip(selected)).clickSound(true)
                .onPress(() -> setRecipeSelectionsSelected(selections, selected));
        button.useStyle(sizeOf(systemRecipeActionButtonWidth, controlHeight), flexShrink(0));
        return button;
    }

    final class SystemRecipeSelectionListWidget extends Widget implements OreUiTooltipProvider {
        private final List<SystemRecipeSelection> selections;
        private final RecipeContentVisualCache visualCache = RecipeContentVisualCache.create();

        private SystemRecipeSelectionListWidget(List<SystemRecipeSelection> selections) {
            this.selections = selections;
            onMouseClicked((input, context) -> {
                if (input.isLeftClick()) {
                    systemRecipeDragSelection = null;
                    systemRecipeDragged = false;
                }
                return EventDispatch.pass;
            });
            onMouseDragged((input, deltaX, deltaY, context) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                SystemRecipeSelection selection = selectionAt(input.mouseRelative(this).y());
                if (selection == null) {
                    return EventDispatch.pass;
                }
                boolean selected = systemRecipeDragSelection != null
                        ? systemRecipeDragSelection
                        : !workspace.activeDatabase().contains(selection.ref());
                systemRecipeDragSelection = selected;
                systemRecipeDragged = true;
                applyRecipeSelection(selection.ref(), selected, false);
                return EventDispatch.consumed;
            });
            onMouseReleased((input, context) -> {
                if (input.isLeftClick()) {
                    systemRecipeDragSelection = null;
                }
                return EventDispatch.pass;
            });
            onMouseClick((input, clickCount, context) -> {
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                if (systemRecipeDragged) {
                    systemRecipeDragged = false;
                    context.consume();
                    return EventDispatch.consumed;
                }
                var local = input.mouseRelative(this);
                SystemRecipeSelection selection = selectionAt(local.y());
                if (selection == null) {
                    return EventDispatch.pass;
                }
                boolean selected = !workspace.activeDatabase().contains(selection.ref());
                applyRecipeSelection(selection.ref(), selected, true);
                context.consume();
                return EventDispatch.consumed;
            });
        }

        int selectionCount() {
            return selections.size();
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            super.renderInternal(canvas, mouseX, mouseY, partialTicks);
            if (selections.isEmpty() || width() <= 0 || height() <= 0) {
                return;
            }
            int first = firstVisibleRow(canvas);
            int last = lastVisibleRow(canvas);
            if (last < first) {
                return;
            }
            Font font = context().font();
            CustomRecipeDatabase active = workspace.activeDatabase();
            for (int index = first; index <= last; index++) {
                renderRowChrome(canvas, active, selections.get(index), index, mouseX, mouseY);
            }
            renderRowTextBatch(canvas, font, first, last);
            renderContentBatch(canvas, first, last, partialTicks);
        }

        @Override
        public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
            if (CirrusUiTheme.shellContext(this) != null) {
                return null;
            }
            int row = rowIndexAt(mouseY);
            if (row < 0 || row >= selections.size()) {
                return super.hoverTooltip(mouseX, mouseY);
            }
            SystemRecipeSelection selection = selections.get(row);
            RowLayout layout = rowLayout(selection, row);
            Tooltip outputsTooltip = RecipeContentSlotsWidget.tooltipAt(
                selection.outputPreviews(),
                mouseX - layout.outputX(),
                mouseY - layout.outputY(),
                listOutputSlotLimit,
                listOutputSlotGap
            );
            if (outputsTooltip != null) {
                return outputsTooltip;
            }
            return systemRecipeSelectionTooltip(selection.record(), selection.ref());
        }

        @Override
        public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
            int row = rowIndexAt(localY);
            if (row < 0 || row >= selections.size()) {
                return null;
            }
            SystemRecipeSelection selection = selections.get(row);
            RowLayout layout = rowLayout(selection, row);
            int slotIdx = RecipeContentSlotsWidget.slotIndexAt(
                localX - layout.outputX(),
                localY - layout.outputY(),
                selection.outputPreviews().size(),
                listOutputSlotLimit,
                listOutputSlotGap
            );
            if (slotIdx >= 0 && slotIdx < selection.outputPreviews().size()) {
                return RecipeContentSlotWidget.richTooltipFor(selection.outputPreviews().get(slotIdx), "OUTPUT");
            }
            return buildSystemRecipeRichTooltip(selection.record(), selection.ref());
        }

        private void renderRowChrome(
            SceneCanvas canvas,
            CustomRecipeDatabase active,
            SystemRecipeSelection selection,
            int index,
            int mouseX,
            int mouseY
        ) {
            int rowY = rowTop(index);
            boolean rowHovered = mouseX >= 0
                    && mouseX < width()
                    && mouseY >= rowY
                    && mouseY < rowY + systemRecipeSelectionRowHeight;
            boolean selected = active.contains(selection.ref()) || active.sourceEnabled(selection.ref().system());
            CirrusControlChrome.renderButtonBackground(
                canvas,
                this,
                0,
                rowY,
                width(),
                systemRecipeSelectionRowHeight,
                selected,
                rowHovered,
                true
            );

            int actionX = Math.max(
                systemRecipeSelectionRowPadding,
                width() - systemRecipeSelectionRowPadding - systemRecipeActionButtonWidth
            );
            int actionY = rowY + Math.max(0, (systemRecipeSelectionRowHeight - controlHeight) / 2);
            boolean actionHovered = rowHovered
                    && mouseX >= actionX
                    && mouseX < actionX + systemRecipeActionButtonWidth
                    && mouseY >= actionY
                    && mouseY < actionY + controlHeight;
            renderAction(canvas, actionX, actionY, active.contains(selection.ref()), actionHovered);
        }

        private void renderRowTextBatch(SceneCanvas canvas, Font font, int first, int last) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            canvas.textBatch(text -> {
                for (int index = first; index <= last; index++) {
                    SystemRecipeSelection selection = selections.get(index);
                    RowLayout layout = rowLayout(selection, index);
                    int textY = layout.rowY() + 4;
                    text.drawStringClipped(
                        selection.fittedLabel(font, layout.textWidth()),
                        layout.textX(),
                        textY,
                        layout.textWidth(),
                        palette.textPrimary(),
                        false
                    );
                    text.drawStringClipped(
                        fitText(font, systemRecipeSelectionStatus(selection.ref()).getString(), layout.textWidth()),
                        layout.textX(),
                        textY + 11,
                        layout.textWidth(),
                        systemRecipeSelectionStatusColor(selection.ref(), palette),
                        false
                    );
                }
            });
        }

        private void renderContentBatch(SceneCanvas canvas, int first, int last, float partialTicks) {
            if (first > last) {
                return;
            }
            for (int index = first; index <= last; index++) {
                SystemRecipeSelection selection = selections.get(index);
                RowLayout layout = rowLayout(selection, index);
                if (layout.outputWidth() <= 0) {
                    continue;
                }
                RecipeContentSlotsWidget.renderBackgrounds(
                    canvas,
                    this,
                    selection.outputPreviews(),
                    layout.outputX(),
                    layout.outputY(),
                    listOutputSlotLimit,
                    listOutputSlotGap,
                    true
                );
            }
            ContentRenderBatch.render(canvas, partialTicks, batch -> {
                for (int index = first; index <= last; index++) {
                    SystemRecipeSelection selection = selections.get(index);
                    RowLayout layout = rowLayout(selection, index);
                    if (layout.outputWidth() <= 0) {
                        continue;
                    }
                    RecipeContentSlotsWidget.submitContents(
                        batch,
                        visualCache,
                        selection.outputPreviews(),
                        layout.outputX(),
                        layout.outputY(),
                        listOutputSlotLimit,
                        listOutputSlotGap,
                        true
                    );
                }
            });
            Font font = context().font();
            canvas.textBatch(text -> {
                for (int index = first; index <= last; index++) {
                    SystemRecipeSelection selection = selections.get(index);
                    RowLayout layout = rowLayout(selection, index);
                    RecipeContentSlotsWidget.drawOverflowIndicator(
                        text,
                        font,
                        selection.outputPreviews(),
                        layout.outputX(),
                        layout.outputY(),
                        listOutputSlotLimit,
                        listOutputSlotGap
                    );
                }
            });
        }

        private RowLayout rowLayout(SystemRecipeSelection selection, int index) {
            int rowY = rowTop(index);
            int actionX = Math.max(
                systemRecipeSelectionRowPadding,
                width() - systemRecipeSelectionRowPadding - systemRecipeActionButtonWidth
            );
            int textX = systemRecipeSelectionRowPadding;
            int outputWidth = listOutputStripWidth(selection.outputPreviews().size());
            int outputX = outputWidth == 0
                    ? actionX - systemRecipeSelectionActionGap
                    : Math.max(textX, actionX - systemRecipeSelectionActionGap - outputWidth);
            int textWidth = Math.max(0, outputX - textX - systemRecipeSelectionActionGap);
            int outputY = rowY + Math.max(0, (systemRecipeSelectionRowHeight - RecipeContentSlotWidget.slotSize) / 2);
            return new RowLayout(rowY, textX, textWidth, outputX, outputY, outputWidth);
        }

        private void renderAction(SceneCanvas canvas, int x, int y, boolean selected, boolean hovered) {
            CirrusControlChrome.renderButtonBackground(
                canvas,
                this,
                x,
                y,
                systemRecipeActionButtonWidth,
                controlHeight,
                false,
                hovered,
                true
            );
            boolean dark = CirrusUiTheme.isDark(this);
            SizedTexture rawIcon = selected
                    ? (dark && hovered ? CirrusTextures.Icon.Small.minusSelected : CirrusTextures.Icon.Small.minus)
                    : (dark && hovered ? CirrusTextures.Icon.Small.plusSelected : CirrusTextures.Icon.Small.plus);
            SizedTexture icon = CirrusThemeIcons.resolveSized(rawIcon, this);
            int iconX = x + CirrusControlChrome.centeredIconX(systemRecipeActionButtonWidth, icon.width());
            int iconY = y + CirrusControlChrome.centeredIconY(controlHeight, icon.height(), false);
            canvas.texture(icon, iconX, iconY, icon.width(), icon.height());
        }

        private record RowLayout(int rowY, int textX, int textWidth, int outputX, int outputY, int outputWidth) {}

        private int firstVisibleRow(SceneCanvas canvas) {
            var clip = canvas.currentClip();
            if (clip == null) {
                return 0;
            }
            var origin = localToScene(0, 0);
            int localTop = Math.max(0, (int) Math.floor(clip.y() - origin.y()));
            return Math.clamp(localTop / rowStride() - 1, 0, selections.size() - 1);
        }

        private int lastVisibleRow(SceneCanvas canvas) {
            var clip = canvas.currentClip();
            if (clip == null) {
                return selections.size() - 1;
            }
            var origin = localToScene(0, 0);
            int localBottom = Math.min(height(), (int) Math.ceil(clip.bottom() - origin.y()));
            return Math.clamp(localBottom / rowStride() + 1, 0, selections.size() - 1);
        }

        private @Nullable SystemRecipeSelection selectionAt(double localY) {
            int row = rowIndexAt(localY);
            return row < 0 ? null : selections.get(row);
        }

        private int rowIndexAt(double localY) {
            if (localY < 0) {
                return -1;
            }
            int stride = rowStride();
            int row = (int) (localY / stride);
            if (row < 0 || row >= selections.size()) {
                return -1;
            }
            int yInRow = (int) (localY - (double) row * stride);
            return yInRow >= 0 && yInRow < systemRecipeSelectionRowHeight ? row : -1;
        }

        private int rowTop(int index) {
            return index * rowStride();
        }

        private int rowStride() {
            return systemRecipeSelectionRowHeight + systemRecipeSelectionRowGap;
        }

    }

    private List<SystemRecipeSelection> systemRecipeSelections(Namespace source) throws SearchParseException {
        ArrayList<RecipeDatabaseResult> filtered = new ArrayList<>();
        for (RecipeDatabaseResult candidate : systemCatalogIndex.search(searchBox.text(), source)) {
            if (source.equals(candidate.record().recipe().systemId())) {
                filtered.add(candidate);
            }
        }

        ArrayList<SystemRecipeSelection> selections = new ArrayList<>();
        for (RecipeDatabaseResult candidate : sort(filtered)) {
            DatabaseRecipeRef ref = DatabaseRecipeRef.fromEntry(candidate.record().recipe());
            if (ref != null) {
                selections.add(new SystemRecipeSelection(candidate.record(), ref));
            }
        }
        return List.copyOf(selections);
    }

    private List<RecipeSystem<?>> sortedSystems() {
        return systems.stream().sorted(Comparator.comparing(system -> system.systemId().toString())).toList();
    }

    private void addResultSections(List<RecipeDatabaseResult> records) {
        addResultBuckets(buildResultBuckets(records, sortMode));
    }

    private void addResultBuckets(List<ResultCategoryBucket> buckets) {
        if (!buckets.isEmpty()) {
            VirtualizedResultSectionsWidget widget = new VirtualizedResultSectionsWidget(
                CirrusLangs.Calculator.Database.results.component(),
                buckets
            );
            widget.useStyle(
                widthOf(TaffyDimension.percent(1f)),
                heightOf(widget.contentHeight()),
                minWidth(0),
                flexShrink(0)
            );
            results.addWidget(widget);
        }
    }

    private static List<ResultCategoryBucket> buildResultBuckets(
        List<RecipeDatabaseResult> records,
        SortMode sortMode
    ) {
        if (records.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<String, ResultCategoryBucket> groups = new LinkedHashMap<>();
        if (sortMode == SortMode.database) {
            for (RecipeDatabaseResult result : records) {
                RecipeDatabaseRecord record = result.record();
                String stableKey = "database:" + record.database().id();
                ResultCategoryBucket bucket = groups.get(stableKey);
                if (bucket == null) {
                    bucket = new ResultCategoryBucket(
                        stableKey,
                        Component.literal(record.database().name()),
                        new ArrayList<>()
                    );
                    groups.put(stableKey, bucket);
                }
                bucket.records().add(result);
            }
            return List.copyOf(groups.values());
        }
        // When grouping by system/category, every record of the same systemId maps to the exact same bucket
        HashMap<Namespace, ResultCategoryBucket> bucketBySystem = new HashMap<>(64);
        boolean bySystem = sortMode == SortMode.system;
        for (RecipeDatabaseResult result : records) {
            RecipeDatabaseRecord record = result.record();
            Namespace sysId = record.recipe().systemId();
            ResultCategoryBucket bucket = bucketBySystem.get(sysId);
            if (bucket == null) {
                String rawKey = bySystem ? systemGroupKey(record) : naturalResultCategoryStatic(record);
                String stableKey = (bySystem ? "system:" : "category:") + rawKey;
                bucket = groups.get(stableKey);
                if (bucket == null) {
                    Component title = CirrusLangs.Calculator.Database.systemGroup
                            .component(DatabaseCategoryTree.formatFolderTag(rawKey));
                    bucket = new ResultCategoryBucket(stableKey, title, new ArrayList<>());
                    groups.put(stableKey, bucket);
                }
                bucketBySystem.put(sysId, bucket);
            }
            bucket.records().add(result);
        }
        return List.copyOf(groups.values());
    }

    private static String naturalResultCategoryStatic(RecipeDatabaseRecord record) {
        List<Namespace> tags = record.systemTags();
        if (!tags.isEmpty()) {
            return tags.getFirst().toString();
        }
        return record.recipe().systemId().root();
    }

    private record ResultCategoryBucket(String stableKey, Component title, ArrayList<RecipeDatabaseResult> records) {}

    private int resultBatchHeight(int count) {
        if (count <= 0) {
            return 0;
        }
        if (viewMode == ViewMode.list) {
            return count * listRowHeight + Math.max(0, count - 1) * listRowGap;
        }
        int rows = (count + gridBatchColumns - 1) / gridBatchColumns;
        return rows * gridCardHeight + Math.max(0, rows - 1) * gridGap;
    }

    private int visualIndex(int visualCount) {
        if (visualCount <= 1) {
            return 0;
        }
        Minecraft minecraft = Minecraft.getInstance();
        long tick = minecraft.level == null ? 0L : minecraft.level.getGameTime();
        return (int) ((tick / 20L) % visualCount);
    }

    private static String fitText(Font font, String value, int available) {
        if (available <= 0 || value == null || value.isBlank()) {
            return "";
        }
        if (font.width(value) <= available) {
            return value;
        }
        int ellipsisWidth = font.width("...");
        if (available <= ellipsisWidth) {
            return "";
        }
        return font.plainSubstrByWidth(value, Math.max(0, available - ellipsisWidth)).stripTrailing() + "...";
    }

    public VirtualizedResultSectionsWidget debugCreateVirtualizedResults() {
        return new VirtualizedResultSectionsWidget(Component.empty(), List.of());
    }

    public final class VirtualizedResultSectionsWidget extends Widget implements OreUiTooltipProvider {
        private static final int sectionTitleOuterHeight = 0;
        private static final int categoryOuterPadding = resultSectionBodyPadding;
        private static final int categoryInnerPadding = resultCategoryGroupPadding;
        private static final int categoryHeaderGap = 2;
        private static final int categoryGap = 3;
        private static final int initialPlannedCardCapacity = 96;

        private final Component title;
        private final List<VirtualResultCategory> categories;
        private final int contentHeight;
        private final int totalCardCount;
        private final Map<Integer, ResultCard> cardCache = new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, ResultCard> eldest) {
                return size() > 256;
            }
        };
        private final RecipeContentVisualCache visualCache = RecipeContentVisualCache.create();
        private final RenderPlan renderPlan = new RenderPlan();
        private @Nullable PressedResultCardTarget pressedTarget;
        private boolean pressedTargetDragged;

        private VirtualizedResultSectionsWidget(Component title, List<ResultCategoryBucket> buckets) {
            this.title = title;
            ArrayList<VirtualResultCategory> out = new ArrayList<>(buckets.size());
            int cardOffset = 0;
            int y = sectionTitleOuterHeight;
            for (ResultCategoryBucket bucket : buckets) {
                boolean collapsed = collapsedResultCategories.contains(bucket.stableKey());
                int height = categoryHeight(bucket.records().size(), collapsed);
                out.add(
                    new VirtualResultCategory(
                        bucket.stableKey(),
                        bucket.title(),
                        Collections.unmodifiableList(bucket.records()),
                        cardOffset,
                        y,
                        height,
                        collapsed
                    )
                );
                cardOffset += bucket.records().size();
                y += height + categoryGap;
            }
            this.categories = List.copyOf(out);
            this.contentHeight = this.categories.isEmpty() ? 0 : y - categoryGap;
            this.totalCardCount = cardOffset;
            onMouseClicked((input, context) -> {
                settlePageScrollForInteraction();
                if (!input.isLeftClick()) {
                    return EventDispatch.pass;
                }
                var local = input.mouseRelative(this);
                VirtualResultCategory category = categoryToggleAt(local.x(), local.y());
                if (category != null) {
                    deferAfterMouseDispatch(() -> toggleResultCategory(category));
                    CirrusUiSound.playClickSound();
                    context.consume();
                    return EventDispatch.consumed;
                }
                ResultHit hit = hitAt(local.x(), local.y());
                if (hit == null) {
                    return EventDispatch.pass;
                }
                pressedTarget = new PressedResultCardTarget(
                    hit.globalIndex(),
                    actionAt(hit, local.x(), local.y()),
                    isShiftDown()
                );
                pressedTargetDragged = false;
                context.consume();
                return EventDispatch.consumed;
            });
            onMouseDragged((input, deltaX, deltaY, context) -> {
                if (pressedTarget == null) {
                    return EventDispatch.pass;
                }
                if (Math.abs(deltaX) >= 1.0 || Math.abs(deltaY) >= 1.0) {
                    pressedTargetDragged = true;
                }
                return EventDispatch.pass;
            });
            onMouseReleased((input, context) -> {
                settlePageScrollForInteraction();
                if (pressedTarget == null) {
                    return EventDispatch.pass;
                }
                PressedResultCardTarget pressed = pressedTarget;
                pressedTarget = null;
                if (!input.isLeftClick() || pressedTargetDragged) {
                    pressedTargetDragged = false;
                    return EventDispatch.pass;
                }
                pressedTargetDragged = false;
                var local = input.mouseRelative(this);
                ResultHit hit = hitAt(local.x(), local.y());
                if (hit == null || !pressed.matches(hit.globalIndex(), actionAt(hit, local.x(), local.y()))) {
                    return EventDispatch.pass;
                }
                ResultCard card = card(hit);
                var action = pressed.action();
                if (action == null) {
                    deferAfterMouseDispatch(() -> openRecipeDetail(card.record(), true));
                } else {
                    deferAfterMouseDispatch(
                        () -> activateRecipeCard(card.record(), action, pressed.openRecipeInCalculator(), true)
                    );
                }
                context.consume();
                return EventDispatch.consumed;
            });
            onMouseLeave((mouseX, mouseY, context) -> {
                pressedTarget = null;
                pressedTargetDragged = false;
            });
        }

        private int contentHeight() {
            return contentHeight;
        }

        public int debugContentHeight() {
            return contentHeight;
        }

        public int debugCategoryCount() {
            return categories.size();
        }

        public int debugCardCount() {
            return totalCardCount;
        }

        public boolean debugCategoryCollapsed(int index) {
            return index >= 0 && index < categories.size() && categories.get(index).collapsed();
        }

        public int debugCategoryY(int index) {
            return index >= 0 && index < categories.size() ? categories.get(index).y() : -1;
        }

        public void debugToggleCategory(int index) {
            if (index >= 0 && index < categories.size()) {
                toggleResultCategory(categories.get(index));
            }
        }

        public int debugFirstCategoryY() {
            return categories.isEmpty() ? -1 : categories.getFirst().y();
        }

        public Rect localClipRect(int top, int bottom) {
            return new Rect(0, top, width(), Math.max(0, bottom - top));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            LocalClip clip = localClip(canvas);
            if (categories.isEmpty() || width() <= 0 || height() <= 0 || clip.isEmpty()) {
                return;
            }
            Rect localBounds = localClipRect(clip.top(), clip.bottom());
            canvas.withClip(
                localBounds.x(),
                localBounds.y(),
                localBounds.width(),
                localBounds.height(),
                () -> renderClipped(canvas, clip, mouseX, mouseY, partialTicks)
            );
        }

        private void renderClipped(SceneCanvas canvas, LocalClip clip, int mouseX, int mouseY, float partialTicks) {
            RenderPlan plan = renderPlan.prepare(clip);
            if (plan.hasVisibleSectionHeader() || plan.hasVisibleCategories() || plan.hasVisibleCards()) {
                renderChrome(canvas, plan, mouseX, mouseY);
                renderSlotBackgrounds(canvas, plan);
                if (plan.hasVisibleCards()) {
                    ContentRenderBatch.render(canvas, partialTicks, batch -> submitVisibleSlotContents(batch, plan));
                    renderVisibleSlotAmounts(canvas, plan);
                }
                renderText(canvas, plan);
                renderActions(canvas, plan, mouseX, mouseY);
            }
        }

        private void renderChrome(SceneCanvas canvas, RenderPlan plan, int mouseX, int mouseY) {
            if (plan.hasVisibleSectionHeader()) {
                renderSectionChrome(canvas);
            }
            for (int i = plan.firstCategory(); i <= plan.lastCategory(); i++) {
                VirtualResultCategory category = categories.get(i);
                if (intersects(plan.clip(), category.headerY(), resultCategoryHeaderHeight)) {
                    renderCategoryChrome(canvas, category, mouseX, mouseY);
                }
            }
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard card = plan.card(i);
                renderCardBackground(canvas, card, mouseX, mouseY);
            }
        }

        @Override
        public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
            if (CirrusUiTheme.shellContext(this) != null) {
                return null;
            }
            ResultHit hit = hitAt(mouseX, mouseY);
            if (hit == null) {
                return super.hoverTooltip(mouseX, mouseY);
            }
            @Nullable
            ResultCardAction action = actionAt(hit, mouseX, mouseY);
            ResultCard card = card(hit);
            if (action != null) {
                return recipeActionTooltip(card.record(), action);
            }
            Tooltip outputsTooltip = outputTooltipAt(hit, card, mouseX, mouseY);
            return outputsTooltip == null ? recipeTooltip(card.record()) : outputsTooltip;
        }

        @Override
        public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
            VirtualResultCategory catHeader = categoryToggleAt(localX, localY);
            if (catHeader != null) {
                return OreUiRichTooltip.builder(catHeader.title())
                        .badge(Component.translatable("cirrus.ui.workbench.basket.recipes_badge", catHeader.records().size()), OreUiRichTooltip.Tone.accent)
                        .text(
                            Component.translatable(
                                catHeader.collapsed()
                                        ? "cirrus.ui.workbench.database.group_expand_hint"
                                        : "cirrus.ui.workbench.database.group_collapse_hint"
                            ),
                            OreUiRichTooltip.Tone.secondary
                        ).build();
            }
            ResultHit hit = hitAt(localX, localY);
            if (hit == null) {
                return null;
            }
            ResultCardAction action = actionAt(hit, localX, localY);
            ResultCard card = card(hit);
            if (action != null) {
                return buildRecipeActionRichTooltip(card, action);
            }
            OreUiRichTooltip slotTip = richContentTooltipAt(hit, card, localX, localY);
            if (slotTip != null) {
                return slotTip;
            }
            return buildRecipeCardRichTooltip(card);
        }

        private @Nullable OreUiRichTooltip richContentTooltipAt(
            ResultHit hit,
            ResultCard card,
            double localX,
            double localY
        ) {
            PlannedCard planned = planCard(new PlannedCard(), hit.category(), hit.localIndex());
            if (planned.hasFormula()) {
                int slotDim = RecipeContentSlotWidget.slotSize;
                int stride = slotDim - 1;
                if (localY >= planned.formulaSlotY() && localY < planned.formulaSlotY() + slotDim) {
                    int inIdx = contiguousSlotIndexAt(
                        card.inputs().size(),
                        planned.formulaInShown(),
                        localX - planned.formulaInX(),
                        stride
                    );
                    if (inIdx >= 0) {
                        return RecipeContentSlotWidget.richTooltipFor(card.inputs().get(inIdx), "INPUT");
                    }
                    int outIdx = contiguousSlotIndexAt(
                        planned.outputs().size(),
                        planned.formulaOutShown(),
                        localX - planned.formulaOutX(),
                        stride
                    );
                    if (outIdx >= 0) {
                        return RecipeContentSlotWidget.richTooltipFor(planned.outputs().get(outIdx), "OUTPUT");
                    }
                }
            }
            List<RecipeContent> outputs = displayOutputs(card);
            if (outputs.isEmpty()) {
                return null;
            }
            if (viewMode == ViewMode.grid) {
                GridCell cell = gridCell(hit.category(), hit.localIndex());
                int slotY = cell.y() + Math.max(2, (gridCardHeight - RecipeContentSlotWidget.slotSize) / 2);
                int idx = RecipeContentSlotsWidget
                        .slotIndexAt(localX - cell.x() - 7, localY - slotY, outputs.size(), 1, 0);
                return idx >= 0 ? RecipeContentSlotWidget.richTooltipFor(outputs.get(idx), "OUTPUT") : null;
            }
            int y = cardY(hit.category(), hit.localIndex())
                    + Math.max(0, (listRowHeight - RecipeContentSlotWidget.slotSize) / 2);
            int idx = RecipeContentSlotsWidget.slotIndexAt(
                localX - categoryCardsX() - listRowHorizontalPadding,
                localY - y,
                outputs.size(),
                listOutputSlotLimit,
                listOutputSlotGap
            );
            return idx >= 0 ? RecipeContentSlotWidget.richTooltipFor(outputs.get(idx), "OUTPUT") : null;
        }

        private static int contiguousSlotIndexAt(int total, int shown, double relX, int stride) {
            int count = Math.min(total, Math.max(0, shown));
            if (count <= 0 || relX < 0 || relX >= count * stride + 1) {
                return -1;
            }
            return Math.min(count - 1, (int) (relX / stride));
        }

        private OreUiRichTooltip buildRecipeActionRichTooltip(ResultCard card, ResultCardAction action) {
            RecipeDatabaseRecord record = card.record();
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(shortRecipeLabel(record))
                    .subtitle(action.labelEntry().string()).icon(RecipeContentSlotWidget.previewStack(card.preview()));
            if (action == ResultCardAction.setCalculatorTarget) {
                builder.badge(Component.translatable("cirrus.ui.calculator.database.badge_plan_target"), OreUiRichTooltip.Tone.accent)
                        .text(
                            CirrusLangs.Calculator.Database.actionSetCalculatorDesc.component(),
                            OreUiRichTooltip.Tone.secondary
                        ).footer(Component.translatable("cirrus.ui.calculator.database.footer_plan_target"));
            } else {
                builder.badge(Component.translatable("cirrus.ui.calculator.database.badge_crafting_hud"), OreUiRichTooltip.Tone.positive)
                        .text(
                            CirrusLangs.Calculator.Database.actionSetExecutionDesc.component(),
                            OreUiRichTooltip.Tone.secondary
                        ).footer(Component.translatable("cirrus.ui.calculator.database.footer_crafting_hud"));
            }
            return builder.build();
        }

        private OreUiRichTooltip buildRecipeCardRichTooltip(ResultCard card) {
            RecipeDatabaseRecord record = card.record();
            boolean excluded = false;
            boolean advisory = false;
            for (String tag : record.searchDocument().rawText(CirrusSearchFields.tag)) {
                CanonicalRecipeTag cTag = CanonicalRecipeTag.fromIdOrNull(tag);
                if (cTag == null) {
                    continue;
                }
                if (cTag.isExcludedByDefault()) {
                    excluded = true;
                } else
                    if (cTag.isDiscouragedByDefault()
                            || cTag.isLastResortByDefault()
                            || cTag == CanonicalRecipeTag.resourceGeneration) {
                                advisory = true;
                            }
            }
            Component systemBadge = excluded
                    ? Component.translatable("cirrus.ui.workbench.database.badge_excluded")
                    : advisory
                            ? Component.translatable("cirrus.ui.workbench.database.badge_advisory")
                            : Component.literal(DatabaseCategoryTree.systemLeafLabel(record.recipe().systemId(), List.of()));
            OreUiRichTooltip.Tone badgeTone = excluded
                    ? OreUiRichTooltip.Tone.warning
                    : advisory ? OreUiRichTooltip.Tone.costH : OreUiRichTooltip.Tone.accent;
            OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(shortRecipeLabel(record))
                    .subtitle(card.recipeIdLabel()).icon(RecipeContentSlotWidget.previewStack(card.preview()))
                    .badge(systemBadge, badgeTone);

            List<OreUiRichTooltip.ItemBadge> ins = toItemBadges(card.inputs());
            List<OreUiRichTooltip.ItemBadge> outs = toItemBadges(displayOutputs(card));
            if (!ins.isEmpty() || !outs.isEmpty()) {
                builder.itemFlow(Component.translatable("cirrus.ui.workbench.common.formula"), ins, outs);
            }
            builder.keyValue(Component.translatable("cirrus.ui.workbench.database.system_label"), Component.literal(DatabaseCategoryTree.systemLeafLabel(record.recipe().systemId(), List.of())), OreUiRichTooltip.Tone.secondary);
            GridSpec grid = card.gridSize();
            if (grid != null) {
                builder.keyValue(Component.translatable("cirrus.ui.workbench.database.grid_label"), Component.literal(grid.width() + "\u00d7" + grid.height()), OreUiRichTooltip.Tone.secondary);
            }
            if (card.energyAmount() > 0L) {
                builder.keyValue(Component.translatable("cirrus.ui.workbench.database.energy_label"), Component.literal(formatCompactEnergy(card.energyAmount())), OreUiRichTooltip.Tone.costK);
            }
            if (card.timeTicks() > 0L) {
                builder.keyValue(Component.translatable("cirrus.ui.workbench.database.duration_label"), Component.literal(formatCompactTicks(card.timeTicks())), OreUiRichTooltip.Tone.costP);
            }
            List<String> traits = new ArrayList<>();
            if (card.hasGuaranteed()) {
                traits.add("Guaranteed");
            }
            if (card.hasChance()) {
                traits.add("Chance");
            }
            if (card.hasDurability()) {
                traits.add("Durability");
            }
            if (card.hasPolicy()) {
                traits.add("Policy");
            }
            if (!traits.isEmpty()) {
                builder.keyValue("Traits", String.join(" \u00b7 ", traits), OreUiRichTooltip.Tone.secondary);
            }
            if (excluded) {
                builder.text(
                    CirrusLangs.Calculator.Database.screeningExcluded.component(),
                    OreUiRichTooltip.Tone.warning
                );
            } else if (advisory) {
                builder.text(
                    CirrusLangs.Calculator.Database.screeningAdvisory.component(),
                    OreUiRichTooltip.Tone.costH
                );
            }
            return builder.footer(Component.translatable("cirrus.ui.calculator.database.footer_card_actions")).build();
        }

        private void renderSectionChrome(SceneCanvas canvas) {
            canvas.texture(CirrusUiTheme.textures(this).recessed(), 0, 0, width(), sectionHeaderHeight);
        }

        private void drawSectionText(SceneCanvas.TextBatch text, Font font, CirrusPalette palette) {
            text.drawStringClipped(
                fitText(
                    font,
                    title.getString(),
                    Math.max(0, width() - sectionHeaderPaddingLeft - sectionHeaderPaddingRight)
                ),
                sectionHeaderPaddingLeft,
                4,
                Math.max(0, width() - sectionHeaderPaddingLeft - sectionHeaderPaddingRight),
                palette.textPrimary(),
                false
            );
        }

        private void renderCategoryChrome(SceneCanvas canvas, VirtualResultCategory category, int mouseX, int mouseY) {
            int bodyX = categoryInnerX();
            int bodyWidth = categoryInnerWidth();
            CirrusPalette palette = CirrusUiTheme.palette(this);
            boolean hovered = mouseX >= bodyX
                    && mouseX < bodyX + bodyWidth
                    && mouseY >= category.headerY()
                    && mouseY < category.headerY() + resultCategoryHeaderHeight;
            OreUiPaint.raisedCard(
                canvas,
                bodyX,
                category.headerY(),
                bodyWidth,
                resultCategoryHeaderHeight,
                palette,
                hovered,
                false
            );
            int gx = bodyX + 7;
            int gy = category.headerY() + Math.max(4, (resultCategoryHeaderHeight - 7) / 2);
            int accent = palette.focusRing();
            canvas.fill(gx, gy, 7, 2, accent);
            canvas.fill(gx, gy + 3, 7, 1, OreUiPaint.withAlpha(accent, 0.78f));
            canvas.fill(gx, gy + 5, 7, 2, OreUiPaint.withAlpha(accent, 0.62f));
        }

        private void renderText(SceneCanvas canvas, RenderPlan plan) {
            Font font = context().font();
            CirrusPalette palette = CirrusUiTheme.palette(this);
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard visible = plan.card(i);
                renderCardBadges(canvas, font, visible, plan.clip(), palette);
            }
            canvas.textBatch(text -> {
                if (plan.hasVisibleSectionHeader()) {
                    drawSectionText(text, font, palette);
                }
                for (int categoryIndex = plan.firstCategory(); categoryIndex <= plan.lastCategory(); categoryIndex++) {
                    VirtualResultCategory category = categories.get(categoryIndex);
                    if (intersects(plan.clip(), category.headerY(), resultCategoryHeaderHeight)) {
                        drawCategoryText(text, font, category, palette);
                    }
                }
                for (int i = 0; i < plan.cardCount(); i++) {
                    PlannedCard visible = plan.card(i);
                    ResultCard card = visible.card();
                    if (viewMode == ViewMode.grid) {
                        drawHighlightedText(
                            text,
                            font,
                            plan.clip(),
                            card,
                            card.fittedShortLabel(font, visible.titleMaxWidth()),
                            visible.textX(),
                            visible.y() + 6,
                            visible.titleMaxWidth(),
                            palette
                        );
                        if (visible.subtitleMaxWidth() > 24) {
                            drawVisibleText(
                                text,
                                font,
                                plan.clip(),
                                card.fittedSystemLabel(font, visible.subtitleMaxWidth()),
                                visible.subtitleX(),
                                visible.y() + 24,
                                visible.subtitleMaxWidth(),
                                palette.textMuted()
                            );
                        }
                    } else {
                        drawHighlightedText(
                            text,
                            font,
                            plan.clip(),
                            card,
                            card.fittedShortLabel(font, visible.titleMaxWidth()),
                            visible.textX(),
                            visible.y() + 5,
                            visible.titleMaxWidth(),
                            palette
                        );
                        if (visible.subtitleMaxWidth() > 28) {
                            drawVisibleText(
                                text,
                                font,
                                plan.clip(),
                                card.fittedRecipeIdLabel(font, visible.subtitleMaxWidth()),
                                visible.subtitleX(),
                                visible.y() + 18,
                                visible.subtitleMaxWidth(),
                                palette.textMuted()
                            );
                        }
                    }
                    drawFormulaOverflowBadges(text, font, visible, plan.clip(), palette);
                }
            });
        }

        private void renderCardBadges(
            SceneCanvas canvas,
            Font font,
            PlannedCard visible,
            LocalClip clip,
            CirrusPalette palette
        ) {
            ResultCard card = visible.card();
            int metaY = viewMode == ViewMode.grid ? visible.y() + 24 : visible.y() + 18;
            if (!intersects(clip, metaY, font.lineHeight + 2)) {
                return;
            }
            int x = visible.textX();
            int maxRight = visible.textX() + visible.textWidth();
            boolean first = true;

            String typeLabel = DatabaseCategoryTree.systemLeafLabel(card.record().recipe().systemId(), List.of());
            GridSpec gridSize = card.gridSize();
            if (gridSize != null) {
                String gridText = gridSize.width() + "\u00d7" + gridSize.height();
                typeLabel = typeLabel.isEmpty() ? gridText : typeLabel + " " + gridText;
            }
            if (!typeLabel.isEmpty()) {
                x = drawMetaSegment(
                    canvas,
                    font,
                    typeLabel,
                    x,
                    metaY,
                    maxRight,
                    palette.textSecondary(),
                    false,
                    palette
                );
                first = false;
            }
            if (card.energyAmount() > 0L) {
                String feText = formatCompactEnergy(card.energyAmount());
                x = drawMetaSegmentWithGlyph(
                    canvas,
                    font,
                    feText,
                    x,
                    metaY,
                    maxRight,
                    palette.costK(),
                    !first,
                    palette,
                    true
                );
                first = false;
            }
            if (card.timeTicks() > 0L) {
                String timeText = formatCompactTicks(card.timeTicks());
                x = drawMetaSegmentWithGlyph(
                    canvas,
                    font,
                    timeText,
                    x,
                    metaY,
                    maxRight,
                    palette.costP(),
                    !first,
                    palette,
                    false
                );
                first = false;
            }
            if (card.hasChance()) {
                x = drawMetaSegment(canvas, font, "Chance", x, metaY, maxRight, palette.textMuted(), !first, palette);
                first = false;
            } else if (card.hasDurability()) {
                x = drawMetaSegment(
                    canvas,
                    font,
                    "Durability",
                    x,
                    metaY,
                    maxRight,
                    palette.textMuted(),
                    !first,
                    palette
                );
                first = false;
            } else if (card.hasGuaranteed()) {
                x = drawMetaSegment(
                    canvas,
                    font,
                    "Guaranteed",
                    x,
                    metaY,
                    maxRight,
                    palette.textMuted(),
                    !first,
                    palette
                );
                first = false;
            } else if (card.hasPolicy()) {
                x = drawMetaSegment(canvas, font, "Policy", x, metaY, maxRight, palette.textMuted(), !first, palette);
                first = false;
            }
            int remainStart = first ? x : x + 4;
            visible.setSubtitleBounds(remainStart, viewMode == ViewMode.grid ? 0 : Math.max(0, maxRight - remainStart));
        }

        private int drawMetaSegment(
            SceneCanvas canvas,
            Font font,
            String text,
            int x,
            int y,
            int maxRight,
            int color,
            boolean separator,
            CirrusPalette palette
        ) {
            int sepW = separator ? font.width(" \u00b7 ") : 0;
            int w = font.width(text);
            if (x + sepW + w > maxRight) {
                if (!separator && maxRight - x >= 28) {
                    ChromeText.drawFitted(canvas, Component.literal(text), x, y, maxRight - x, color);
                    return maxRight;
                }
                return x;
            }
            int cursor = x;
            if (separator) {
                canvas.drawString(" \u00b7 ", cursor, y, palette.textMuted(), false);
                cursor += sepW;
            }
            canvas.drawString(text, cursor, y, color, false);
            return cursor + w;
        }

        private int drawMetaSegmentWithGlyph(
            SceneCanvas canvas,
            Font font,
            String text,
            int x,
            int y,
            int maxRight,
            int glyphColor,
            boolean separator,
            CirrusPalette palette,
            boolean bolt
        ) {
            int sepW = separator ? font.width(" \u00b7 ") : 0;
            int glyphW = 6;
            int textW = font.width(text);
            if (x + sepW + glyphW + textW > maxRight) {
                return x;
            }
            int cursor = x;
            if (separator) {
                canvas.drawString(" \u00b7 ", cursor, y, palette.textMuted(), false);
                cursor += sepW;
            }
            if (bolt) {
                canvas.fill(cursor + 2, y + 1, 2, 1, glyphColor);
                canvas.fill(cursor + 1, y + 2, 2, 1, glyphColor);
                canvas.fill(cursor + 1, y + 3, 3, 1, glyphColor);
                canvas.fill(cursor + 2, y + 4, 2, 1, glyphColor);
                canvas.fill(cursor + 1, y + 5, 2, 1, glyphColor);
            } else {
                canvas.strokeRect(cursor, y + 1, 5, 5, glyphColor, 1);
                canvas.fill(cursor + 2, y + 2, 1, 2, glyphColor);
                canvas.fill(cursor + 2, y + 3, 2, 1, glyphColor);
            }
            canvas.drawString(text, cursor + glyphW, y, palette.textSecondary(), false);
            return cursor + glyphW + textW;
        }

        private void drawCategoryText(
            SceneCanvas.TextBatch text,
            Font font,
            VirtualResultCategory category,
            CirrusPalette palette
        ) {
            int bodyX = categoryInnerX();
            int titleX = bodyX + resultCategoryHeaderPaddingLeft + 14;
            int countRight = categoryToggleX() - resultCategoryToggleGap;
            String countLabel = Component.translatable("cirrus.ui.workbench.assistant.recipes_count", category.records().size()).getString();
            int countW = font.width(countLabel);
            if (countRight - countW <= titleX + 36) {
                countLabel = String.valueOf(category.records().size());
                countW = font.width(countLabel);
            }
            int titleWidth = Math.max(0, countRight - countW - 8 - titleX);
            int textY = category.headerY() + Math.max(4, (resultCategoryHeaderHeight - font.lineHeight) / 2);
            text.drawStringClipped(
                fitText(font, category.title().getString(), titleWidth),
                titleX,
                textY,
                titleWidth,
                palette.textPrimary(),
                false
            );
            if (countRight - countW > titleX + 12) {
                text.drawString(countLabel, countRight - countW - 2, textY, palette.textMuted(), false);
            }
        }

        private void renderSlotBackgrounds(SceneCanvas canvas, RenderPlan plan) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            boolean dark = OreUiPaint.isDark(palette);
            int casing = dark ? OreUiPaint.outerInk(palette) : palette.cardSurface();
            int slotDim = RecipeContentSlotWidget.slotSize;
            int stride = slotDim - 1;
            VisualTexture slotTex = CirrusUiTheme.textures(this).slotBase();
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard card = plan.card(i);
                if (viewMode == ViewMode.grid && !card.outputs().isEmpty()) {
                    canvas.fill(
                        card.slotX() - 2,
                        card.slotY() - 2,
                        slotDim + 4,
                        slotDim + 4,
                        OreUiPaint.cardFooter(palette)
                    );
                    canvas.strokeRect(
                        card.slotX() - 2,
                        card.slotY() - 2,
                        slotDim + 4,
                        slotDim + 4,
                        OreUiPaint.cardDivider(palette),
                        1
                    );
                }
                RecipeContentSlotsWidget.renderBackgrounds(
                    canvas,
                    this,
                    card.outputs(),
                    card.slotX(),
                    card.slotY(),
                    card.slotLimit(),
                    card.slotGap(),
                    true
                );
                if (card.hasFormula()) {
                    canvas.fill(
                        card.formulaBoxX(),
                        card.formulaBoxY(),
                        card.formulaBoxW(),
                        card.formulaBoxH(),
                        OreUiPaint.cardFooter(palette)
                    );
                    canvas.strokeRect(
                        card.formulaBoxX(),
                        card.formulaBoxY(),
                        card.formulaBoxW(),
                        card.formulaBoxH(),
                        OreUiPaint.cardDivider(palette),
                        1
                    );
                    int inTotalSlots = card.formulaInShown() + (card.formulaInOverflow() > 0 ? 1 : 0);
                    for (int k = 0; k < inTotalSlots; k++) {
                        int ix = card.formulaInX() + k * stride;
                        canvas.texture(slotTex, ix, card.formulaSlotY(), slotDim, slotDim);
                        if (k == card.formulaInShown() && card.formulaInOverflow() > 0) {
                            canvas.strokeRect(
                                ix,
                                card.formulaSlotY(),
                                slotDim,
                                slotDim,
                                OreUiPaint.withAlpha(palette.focusRing(), 0.55f),
                                1
                            );
                        }
                    }
                    int outTotalSlots = card.formulaOutShown() + (card.formulaOutOverflow() > 0 ? 1 : 0);
                    if (inTotalSlots > 0 && outTotalSlots > 0) {
                        int midY = card.formulaSlotY() + slotDim / 2;
                        int ax0 = card.formulaArrowX() + 2;
                        int ax1 = card.formulaArrowX() + card.formulaArrowW() - 2;
                        OreUiRecipeGrid.drawRecipeArrow(canvas, ax0, ax1, midY, palette, false);
                    }

                    for (int k = 0; k < outTotalSlots; k++) {
                        int ox = card.formulaOutX() + k * stride;
                        canvas.texture(slotTex, ox, card.formulaSlotY(), slotDim, slotDim);
                        if (k == card.formulaOutShown() && card.formulaOutOverflow() > 0) {
                            canvas.strokeRect(
                                ox + 1,
                                card.formulaSlotY() + 1,
                                slotDim - 2,
                                slotDim - 2,
                                OreUiPaint.withAlpha(palette.focusRing(), 0.55f),
                                1
                            );
                        }
                    }
                    if (card.formulaOutShown() > 0) {
                        canvas.strokeRect(
                            card.formulaOutX() + 1,
                            card.formulaSlotY() + 1,
                            slotDim - 2,
                            slotDim - 2,
                            OreUiPaint.withAlpha(palette.costS(), 0.48f),
                            1
                        );
                    }
                }
            }
        }

        private void renderActions(SceneCanvas canvas, RenderPlan plan, int mouseX, int mouseY) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            for (int categoryIndex = plan.firstCategory(); categoryIndex <= plan.lastCategory(); categoryIndex++) {
                VirtualResultCategory category = categories.get(categoryIndex);
                if (intersects(plan.clip(), category.headerY(), resultCategoryHeaderHeight)) {
                    renderCategoryToggle(canvas, category, mouseX, mouseY);
                }
            }
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard card = plan.card(i);
                for (ResultCardAction action : ResultCardAction.buttons()) {
                    ActionRenderState state = actionRenderState(card, action, mouseX, mouseY);
                    boolean primaryHover = state.hovered() && action == ResultCardAction.setExecutionTarget;
                    OreUiPaint.raisedButton(
                        canvas,
                        state.x(),
                        card.actionY(),
                        resultCardActionButtonSize,
                        resultCardActionButtonSize,
                        palette,
                        state.down(),
                        state.hovered(),
                        primaryHover,
                        false
                    );
                }
            }
            for (ResultCardAction action : ResultCardAction.buttons()) {
                SizedTexture normalIcon = CirrusThemeIcons.resolveSized(action.icon(), this);
                SizedTexture invertedIcon = CirrusThemeIcons.resolveSized(
                    action.icon(),
                    WorkbenchThemeMode.obsidianBlueprint
                );
                for (int i = 0; i < plan.cardCount(); i++) {
                    PlannedCard card = plan.card(i);
                    ActionRenderState state = actionRenderState(card, action, mouseX, mouseY);
                    boolean whiteIcon = state.hovered()
                            && (!state.down() || action == ResultCardAction.setExecutionTarget);
                    SizedTexture icon = whiteIcon ? invertedIcon : normalIcon;
                    int iconX = state.x() + CirrusControlChrome.centeredIconX(resultCardActionButtonSize, icon.width());
                    int iconY = card.actionY()
                            + CirrusControlChrome
                                    .centeredIconY(resultCardActionButtonSize, icon.height(), state.down());
                    canvas.texture(icon, iconX, iconY, icon.width(), icon.height());
                }
            }
        }

        private void renderCategoryToggle(SceneCanvas canvas, VirtualResultCategory category, int mouseX, int mouseY) {
            int bodyX = categoryInnerX();
            int bodyWidth = categoryInnerWidth();
            int x = categoryToggleX();
            int y = category.headerY() + Math.max(0, (resultCategoryHeaderHeight - resultCategoryToggleSize) / 2);
            boolean hovered = mouseX >= bodyX
                    && mouseX < bodyX + bodyWidth
                    && mouseY >= category.headerY()
                    && mouseY < category.headerY() + resultCategoryHeaderHeight;
            CirrusControlChrome.renderButtonBackground(
                canvas,
                this,
                x,
                y,
                resultCategoryToggleSize,
                resultCategoryToggleSize,
                false,
                hovered,
                true
            );
            boolean dark = CirrusUiTheme.isDark(this);
            SizedTexture rawIcon = category.collapsed()
                    ? (dark && hovered ? CirrusTextures.Icon.Small.arrowRightSelected : CirrusTextures.Icon.Small.arrowRight)
                    : (dark && hovered ? CirrusTextures.Icon.arrowDownSelected : CirrusTextures.Icon.arrowDown);
            SizedTexture icon = CirrusThemeIcons.resolveSized(rawIcon, this);
            canvas.texture(
                icon,
                x + CirrusControlChrome.centeredIconX(resultCategoryToggleSize, icon.width()),
                y + CirrusControlChrome.centeredIconY(resultCategoryToggleSize, icon.height(), false),
                icon.width(),
                icon.height()
            );
        }

        private void renderVisibleSlotAmounts(SceneCanvas canvas, RenderPlan plan) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            int slotDim = RecipeContentSlotWidget.slotSize;
            int formulaStride = slotDim - 1;
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard card = plan.card(i);
                List<RecipeContent> outputs = card.outputs();
                int visibleOut = Math.min(outputs.size(), card.slotLimit());
                int hiddenOut = !card.hasFormula() ? Math.max(0, outputs.size() - visibleOut) : 0;
                int outStride = slotDim + Math.max(0, card.slotGap());
                for (int k = 0; k < visibleOut; k++) {
                    int sx = card.slotX() + k * outStride;
                    boolean showOverflowBadge = hiddenOut > 0 && k == visibleOut - 1;
                    if (showOverflowBadge) {
                        OreUiSlotAmount.drawCornerBadge(
                            canvas,
                            sx,
                            card.slotY(),
                            slotDim,
                            "+" + NumberUtils.toSuffix(hiddenOut),
                            OreUiSlotAmount.overflowBadgeColor(palette),
                            false,
                            palette
                        );
                        continue;
                    }
                    long amt = outputs.get(k).amount();
                    if (amt > 1L) {
                        OreUiSlotAmount.drawInSlot(canvas, sx, card.slotY(), slotDim, amt, palette);
                    }
                }
                if (card.hasFormula()) {
                    List<RecipeContent> ins = card.card().inputs();
                    int inCount = Math.min(ins.size(), card.formulaInShown());
                    for (int k = 0; k < inCount; k++) {
                        RecipeContent inContent = ins.get(k);
                        PresentationContext inCtx = PresentationContext.of(
                            DisplaySurface.slotList,
                            PresentationSide.input,
                            false,
                            inContent.amount(),
                            inContent.chance()
                        );
                        if (ContentPresentationRegistry.instance().resolve(inContent, inCtx).managesAmountOverlay()) {
                            continue;
                        }
                        long amt = inContent.amount();
                        if (amt > 1L) {
                            OreUiSlotAmount.drawInSlot(
                                canvas,
                                card.formulaInX() + k * formulaStride,
                                card.formulaSlotY(),
                                slotDim,
                                amt,
                                palette
                            );
                        }
                    }
                    int outCount = Math.min(outputs.size(), card.formulaOutShown());
                    for (int k = 0; k < outCount; k++) {
                        long amt = outputs.get(k).amount();
                        if (amt > 1L) {
                            OreUiSlotAmount.drawInSlot(
                                canvas,
                                card.formulaOutX() + k * formulaStride,
                                card.formulaSlotY(),
                                slotDim,
                                amt,
                                palette
                            );
                        }
                    }
                }
            }
        }

        private void submitVisibleSlotContents(ContentRenderBatch batch, RenderPlan plan) {
            int stride = RecipeContentSlotWidget.slotSize - 1;
            for (int i = 0; i < plan.cardCount(); i++) {
                PlannedCard card = plan.card(i);
                card.card().submitSlotVisuals(
                    batch,
                    plan.clip(),
                    card.slotLimit(),
                    card.slotX(),
                    card.slotY(),
                    card.slotGap()
                );
                if (card.hasFormula()) {
                    card.card().submitFormulaVisuals(
                        batch,
                        plan.clip(),
                        card.formulaInShown(),
                        card.formulaInX(),
                        card.formulaOutShown(),
                        card.formulaOutX(),
                        card.formulaSlotY(),
                        stride
                    );
                }
            }
        }

        private PlannedCard planCard(PlannedCard planned, VirtualResultCategory category, int localIndex) {
            ResultCard card = card(category, localIndex);
            List<RecipeContent> outputs = displayOutputs(card);
            List<RecipeContent> inputs = card.inputs();
            int slotDim = RecipeContentSlotWidget.slotSize;
            int stride = slotDim - 1;

            if (viewMode == ViewMode.grid) {
                card.ensureSlotVisuals(1);
                GridCell cell = gridCell(category, localIndex);
                int actionX = cell.x() + cell.width() - resultCardActionColumnWidth + resultCardActionButtonInset;
                int actionY = cell.y() + Math.max(0, (gridCardHeight - resultCardActionButtonSize) / 2);
                int textX = cell.x() + 30;
                int formulaBoxX = 0;
                int formulaBoxY = 0;
                int formulaBoxW = 0;
                int formulaBoxH = 0;
                int formulaSlotY = 0;
                int formulaInX = 0;
                int formulaInShown = 0;
                int formulaInOverflow = 0;
                int formulaArrowX = 0;
                int formulaArrowW = 16;
                int formulaOutX = 0;
                int formulaOutShown = 0;
                int formulaOutOverflow = 0;
                int textRightLimit = actionX - 8;

                if (cell.width() >= 250 && (!inputs.isEmpty() || !outputs.isEmpty())) {
                    int maxFormulaW = Math.min(182, cell.width() - 210 - resultCardActionColumnWidth);
                    int outCap = outputs.size() <= 3 ? outputs.size() : 2;
                    int outOver = Math.max(0, outputs.size() - outCap);
                    int outSlots = outCap + (outOver > 0 ? 1 : 0);
                    int outW = outSlots == 0 ? 0 : outSlots * stride + 1;
                    int inCap = inputs.size() <= 4 ? inputs.size() : 3;
                    int inOver = Math.max(0, inputs.size() - inCap);
                    int inSlots = inCap + (inOver > 0 ? 1 : 0);
                    int inW = inSlots == 0 ? 0 : inSlots * stride + 1;
                    int arrowSpan = (inSlots > 0 && outSlots > 0) ? formulaArrowW : 0;
                    int neededW = 8 + inW + arrowSpan + outW;
                    while (neededW > maxFormulaW && inCap > 1) {
                        inCap--;
                        inOver = Math.max(0, inputs.size() - inCap);
                        inSlots = inCap + (inOver > 0 ? 1 : 0);
                        inW = inSlots * stride + 1;
                        neededW = 8 + inW + arrowSpan + outW;
                    }
                    if (neededW > maxFormulaW && outCap > 1) {
                        outCap--;
                        outOver = Math.max(0, outputs.size() - outCap);
                        outSlots = outCap + (outOver > 0 ? 1 : 0);
                        outW = outSlots * stride + 1;
                        neededW = 8 + inW + arrowSpan + outW;
                    }
                    if (neededW <= maxFormulaW && (inCap > 0 || outCap > 0)) {
                        formulaBoxH = 24;
                        formulaBoxW = neededW;
                        formulaBoxX = actionX - 8 - formulaBoxW;
                        formulaBoxY = cell.y() + Math.max(2, (gridCardHeight - formulaBoxH) / 2);
                        formulaSlotY = formulaBoxY + (formulaBoxH - slotDim) / 2;
                        formulaInX = formulaBoxX + 4;
                        formulaInShown = inCap;
                        formulaInOverflow = inOver;
                        formulaArrowX = formulaInX + inW;
                        formulaOutX = formulaArrowX + arrowSpan;
                        formulaOutShown = outCap;
                        formulaOutOverflow = outOver;
                        textRightLimit = formulaBoxX - 8;
                        card.ensureFormulaVisuals(formulaInShown, formulaOutShown);
                    }
                }
                int textWidth = Math.max(0, textRightLimit - textX);
                return planned.set(
                    category,
                    localIndex,
                    card,
                    outputs,
                    cell.x(),
                    cell.y(),
                    cell.width(),
                    gridCardHeight,
                    cell.x() + 7,
                    cell.y() + Math.max(2, (gridCardHeight - slotDim) / 2),
                    1,
                    0,
                    textX,
                    textWidth,
                    actionX,
                    actionY,
                    formulaBoxX,
                    formulaBoxY,
                    formulaBoxW,
                    formulaBoxH,
                    formulaSlotY,
                    formulaInX,
                    formulaInShown,
                    formulaInOverflow,
                    formulaArrowX,
                    formulaArrowW,
                    formulaOutX,
                    formulaOutShown,
                    formulaOutOverflow
                );
            }
            card.ensureSlotVisuals(listOutputSlotLimit);
            int y = cardY(category, localIndex);
            int outputWidth = listOutputStripWidth(outputs.size());
            int textX = categoryCardsX() + listRowHorizontalPadding + outputWidth + (outputWidth == 0 ? 0 : 7);
            int slotY = y + Math.max(0, (listRowHeight - slotDim) / 2);
            int actionX = categoryCardsX()
                    + categoryCardsWidth()
                    - resultCardActionColumnWidth
                    + resultCardActionButtonInset;
            int actionY = y + Math.max(0, (listRowHeight - resultCardActionButtonSize) / 2);

            int formulaBoxX = 0;
            int formulaBoxY = 0;
            int formulaBoxW = 0;
            int formulaBoxH = 0;
            int formulaSlotY = 0;
            int formulaInX = 0;
            int formulaInShown = 0;
            int formulaInOverflow = 0;
            int formulaArrowX = 0;
            int formulaArrowW = 16;
            int formulaOutX = 0;
            int formulaOutShown = 0;
            int formulaOutOverflow = 0;
            int textRightLimit = actionX - 8;

            if (categoryCardsWidth() >= 360 && (!inputs.isEmpty() || !outputs.isEmpty())) {
                int inCap = inputs.size() <= 4 ? inputs.size() : 3;
                int inOver = Math.max(0, inputs.size() - inCap);
                int inSlots = inCap + (inOver > 0 ? 1 : 0);
                int inW = inSlots == 0 ? 0 : inSlots * stride + 1;
                int outCap = outputs.size() <= 3 ? outputs.size() : 2;
                int outOver = Math.max(0, outputs.size() - outCap);
                int outSlots = outCap + (outOver > 0 ? 1 : 0);
                int outW = outSlots == 0 ? 0 : outSlots * stride + 1;
                int arrowSpan = (inSlots > 0 && outSlots > 0) ? formulaArrowW : 0;
                int neededW = 8 + inW + arrowSpan + outW;
                if (actionX - 8 - neededW > textX + 120) {
                    formulaBoxH = 22;
                    formulaBoxW = neededW;
                    formulaBoxX = actionX - 8 - formulaBoxW;
                    formulaBoxY = y + Math.max(2, (listRowHeight - formulaBoxH) / 2);
                    formulaSlotY = formulaBoxY + (formulaBoxH - slotDim) / 2;
                    formulaInX = formulaBoxX + 4;
                    formulaInShown = inCap;
                    formulaInOverflow = inOver;
                    formulaArrowX = formulaInX + inW;
                    formulaOutX = formulaArrowX + arrowSpan;
                    formulaOutShown = outCap;
                    formulaOutOverflow = outOver;
                    textRightLimit = formulaBoxX - 8;
                    card.ensureFormulaVisuals(formulaInShown, formulaOutShown);
                }
            }
            int textWidth = Math.max(0, textRightLimit - textX);
            return planned.set(
                category,
                localIndex,
                card,
                outputs,
                categoryCardsX(),
                y,
                categoryCardsWidth(),
                listRowHeight,
                categoryCardsX() + listRowHorizontalPadding,
                slotY,
                listOutputSlotLimit,
                listOutputSlotGap,
                textX,
                textWidth,
                actionX,
                actionY,
                formulaBoxX,
                formulaBoxY,
                formulaBoxW,
                formulaBoxH,
                formulaSlotY,
                formulaInX,
                formulaInShown,
                formulaInOverflow,
                formulaArrowX,
                formulaArrowW,
                formulaOutX,
                formulaOutShown,
                formulaOutOverflow
            );
        }

        private void renderCardBackground(SceneCanvas canvas, PlannedCard card, int mouseX, int mouseY) {
            boolean hovered = mouseX >= card.x()
                    && mouseX < card.x() + card.width()
                    && mouseY >= card.y()
                    && mouseY < card.y() + card.height();
            boolean pressed = isCardPressed(card.category(), card.localIndex(), null, mouseX, mouseY);
            CirrusThemeTextures textures = CirrusUiTheme.textures(this);
            canvas.texture(
                pressed ? textures.inset() : hovered ? textures.cardHover() : textures.cardSurface(),
                card.x(),
                card.y(),
                card.width(),
                card.height()
            );
        }

        private void drawFormulaOverflowBadges(
            SceneCanvas.TextBatch text,
            Font font,
            PlannedCard card,
            LocalClip clip,
            CirrusPalette palette
        ) {
            int slotDim = RecipeContentSlotWidget.slotSize;
            int stride = slotDim - 1;
            if (card.hasFormula()) {
                int cy = card.formulaSlotY() + Math.max(1, (slotDim - 7) / 2);
                if (intersects(clip, cy, font.lineHeight)) {
                    if (card.formulaInOverflow() > 0) {
                        String lbl = "+" + card.formulaInOverflow();
                        int sx = card.formulaInX() + card.formulaInShown() * stride;
                        text.drawString(
                            lbl,
                            sx + Math.max(1, (slotDim - font.width(lbl)) / 2),
                            cy,
                            palette.focusRing(),
                            false
                        );
                    }
                    if (card.formulaOutOverflow() > 0) {
                        String lbl = "+" + card.formulaOutOverflow();
                        int sx = card.formulaOutX() + card.formulaOutShown() * stride;
                        text.drawString(
                            lbl,
                            sx + Math.max(1, (slotDim - font.width(lbl)) / 2),
                            cy,
                            palette.focusRing(),
                            false
                        );
                    }
                }
                return;
            }
            // Non-formula card "+N" extra-output badges are rendered with a dark corner scrim
            // inside renderVisibleSlotAmounts(...) so they stay legible over bright/colorful sprites.
        }

        private void drawVisibleText(
            SceneCanvas.TextBatch text,
            Font font,
            LocalClip clip,
            String label,
            int x,
            int y,
            int maxWidth,
            int color
        ) {
            if (intersects(clip, y, font.lineHeight)) {
                text.drawStringClipped(label, x, y, maxWidth, color, false);
            }
        }

        /** Draws the primary label with matched needle ranges emphasized. */
        private void drawHighlightedText(
            SceneCanvas.TextBatch text,
            Font font,
            LocalClip clip,
            ResultCard card,
            String label,
            int x,
            int y,
            int maxWidth,
            CirrusPalette palette
        ) {
            if (!intersects(clip, y, font.lineHeight)) {
                return;
            }
            List<int[]> ranges = card.highlightRangesFor(label);
            if (ranges.isEmpty()) {
                text.drawStringClipped(label, x, y, maxWidth, palette.textPrimary(), false);
                return;
            }
            int cursor = 0;
            int drawX = x;
            int budget = maxWidth;
            for (int[] range : ranges) {
                if (range[0] > cursor) {
                    String before = label.substring(cursor, range[0]);
                    drawX = drawClippedSegment(text, font, before, drawX, y, budget, palette.textPrimary());
                    budget -= font.width(before);
                    if (budget <= 0) {
                        return;
                    }
                }
                String matched = label.substring(range[0], range[1]);
                drawX = drawClippedSegment(text, font, matched, drawX, y, budget, palette.costK());
                budget -= font.width(matched);
                if (budget <= 0) {
                    return;
                }
                cursor = range[1];
            }
            if (cursor < label.length()) {
                drawClippedSegment(text, font, label.substring(cursor), drawX, y, budget, palette.textPrimary());
            }
        }

        private int drawClippedSegment(
            SceneCanvas.TextBatch text,
            Font font,
            String segment,
            int x,
            int y,
            int maxWidth,
            int color
        ) {
            if (maxWidth <= 0 || segment.isEmpty()) {
                return x;
            }
            text.drawStringClipped(segment, x, y, maxWidth, color, false);
            return x + Math.min(maxWidth, font.width(segment));
        }

        private void renderActions(SceneCanvas canvas, PlannedCard card, int mouseX, int mouseY) {
            int globalIndex = card.category().globalOffset() + card.localIndex();
            for (ResultCardAction action : ResultCardAction.buttons()) {
                int actionX = card.actionX()
                        + action.buttonIndex() * (resultCardActionButtonSize + resultCardActionButtonGap);
                boolean hovered = isActionHovered(actionX, card.actionY(), mouseX, mouseY);
                boolean down = pressedTarget != null
                        && !pressedTargetDragged
                        && pressedTarget.matches(globalIndex, action)
                        && actionAt(card.category(), card.localIndex(), mouseX, mouseY) == action;
                CirrusControlChrome.renderButtonBackground(
                    canvas,
                    this,
                    actionX,
                    card.actionY(),
                    resultCardActionButtonSize,
                    resultCardActionButtonSize,
                    down,
                    hovered,
                    true
                );
                SizedTexture icon = CirrusThemeIcons.resolveSized(action.icon(), this);
                int iconX = actionX + CirrusControlChrome.centeredIconX(resultCardActionButtonSize, icon.width());
                int iconY = card.actionY()
                        + CirrusControlChrome.centeredIconY(resultCardActionButtonSize, icon.height(), down);
                canvas.texture(icon, iconX, iconY, icon.width(), icon.height());
            }
        }

        private ActionRenderState actionRenderState(PlannedCard card, ResultCardAction action, int mouseX, int mouseY) {
            int globalIndex = card.category().globalOffset() + card.localIndex();
            int actionX = card.actionX()
                    + action.buttonIndex() * (resultCardActionButtonSize + resultCardActionButtonGap);
            boolean hovered = isActionHovered(actionX, card.actionY(), mouseX, mouseY);
            boolean down = pressedTarget != null
                    && !pressedTargetDragged
                    && pressedTarget.matches(globalIndex, action)
                    && actionAt(card.category(), card.localIndex(), mouseX, mouseY) == action;
            return new ActionRenderState(actionX, hovered, down);
        }

        private @Nullable Tooltip outputTooltipAt(ResultHit hit, ResultCard card, double localX, double localY) {
            PlannedCard planned = planCard(new PlannedCard(), hit.category(), hit.localIndex());
            if (planned.hasFormula()) {
                int slotDim = RecipeContentSlotWidget.slotSize;
                int stride = slotDim - 1;
                if (localY >= planned.formulaSlotY() && localY < planned.formulaSlotY() + slotDim) {
                    Tooltip inTip = contiguousSlotTooltipAt(
                        card.inputs(),
                        planned.formulaInShown(),
                        localX - planned.formulaInX(),
                        slotDim,
                        stride
                    );
                    if (inTip != null) {
                        return inTip;
                    }
                    Tooltip outTip = contiguousSlotTooltipAt(
                        planned.outputs(),
                        planned.formulaOutShown(),
                        localX - planned.formulaOutX(),
                        slotDim,
                        stride
                    );
                    if (outTip != null) {
                        return outTip;
                    }
                }
            }
            List<RecipeContent> outputs = displayOutputs(card);
            if (outputs.isEmpty()) {
                return null;
            }
            if (viewMode == ViewMode.grid) {
                GridCell cell = gridCell(hit.category(), hit.localIndex());
                int slotY = cell.y() + Math.max(2, (gridCardHeight - RecipeContentSlotWidget.slotSize) / 2);
                return RecipeContentSlotsWidget.tooltipAt(outputs, localX - cell.x() - 7, localY - slotY, 1, 0);
            }
            int y = cardY(hit.category(), hit.localIndex())
                    + Math.max(0, (listRowHeight - RecipeContentSlotWidget.slotSize) / 2);
            return RecipeContentSlotsWidget.tooltipAt(
                outputs,
                localX - categoryCardsX() - listRowHorizontalPadding,
                localY - y,
                listOutputSlotLimit,
                listOutputSlotGap
            );
        }

        private static @Nullable Tooltip contiguousSlotTooltipAt(
            List<RecipeContent> contents,
            int shown,
            double relX,
            int slotDim,
            int stride
        ) {
            int count = Math.min(contents.size(), Math.max(0, shown));
            if (count <= 0 || relX < 0 || relX >= count * stride + 1) {
                return null;
            }
            int idx = Math.min(count - 1, (int) (relX / stride));
            return RecipeContentSlotsWidget.tooltipAt(List.of(contents.get(idx)), 1, 1, 1, 0);
        }

        private List<RecipeContent> displayOutputs(ResultCard card) {
            List<RecipeContent> outputs = card.outputs();
            if (!outputs.isEmpty()) {
                return outputs;
            }
            RecipeContent preview = card.preview();
            return preview.isEmpty() ? List.of() : List.of(preview);
        }

        private @Nullable ResultHit hitAt(double localX, double localY) {
            if (localX < categoryCardsX() || localX >= categoryCardsX() + categoryCardsWidth()) {
                return null;
            }
            int categoryIndex = categoryAtY((int) Math.floor(localY));
            if (categoryIndex < 0) {
                return null;
            }
            VirtualResultCategory category = categories.get(categoryIndex);
            if (localY < category.cardsY() || localY >= category.cardsY() + category.cardsHeight()) {
                return null;
            }
            int localIndex = viewMode == ViewMode.grid
                    ? gridIndexAt(category, localX, localY)
                    : listIndexAt(category, localY);
            if (localIndex >= 0 && localIndex < category.records().size()) {
                return new ResultHit(category, localIndex);
            }
            return null;
        }

        private @Nullable VirtualResultCategory categoryHeaderAt(double localX, double localY) {
            int categoryIndex = categoryAtY((int) Math.floor(localY));
            if (categoryIndex < 0) {
                return null;
            }
            VirtualResultCategory category = categories.get(categoryIndex);
            if (localY < category.headerY() || localY >= category.headerY() + resultCategoryHeaderHeight) {
                return null;
            }
            int bodyX = categoryInnerX();
            int bodyWidth = categoryInnerWidth();
            int toggleX = categoryToggleX();
            if (localX >= toggleX && localX < toggleX + resultCategoryToggleSize) {
                return null;
            }
            return localX >= bodyX && localX < bodyX + bodyWidth ? category : null;
        }

        private @Nullable VirtualResultCategory categoryToggleAt(double localX, double localY) {
            int categoryIndex = categoryAtY((int) Math.floor(localY));
            if (categoryIndex < 0) {
                return null;
            }
            VirtualResultCategory category = categories.get(categoryIndex);
            if (localY < category.headerY() || localY >= category.headerY() + resultCategoryHeaderHeight) {
                return null;
            }
            int bodyX = categoryInnerX();
            int bodyWidth = categoryInnerWidth();
            return localX >= bodyX && localX < bodyX + bodyWidth ? category : null;
        }

        private void toggleResultCategory(VirtualResultCategory category) {
            ScrollSnapshot anchor = scrollAnchorForCategory(category);
            boolean nowCollapsed = !category.collapsed();
            if (nowCollapsed) {
                collapsedResultCategories.add(category.stableKey());
            } else {
                collapsedResultCategories.remove(category.stableKey());
            }
            viewStateStore.setResultCategoryCollapsed(category.stableKey(), nowCollapsed);
            preserveScrollOnNextApply = false;
            restoreSavedScrollOnNextApply = false;
            clearPendingScrollRestore();
            long requestId = ++queryRequestId;
            // Collapsing is view-only state: when the last applied result still
            // matches the current query, rebuild the sections widget from its
            // buckets instead of re-running search + sort over every record.
            QueryBuildResult last = lastAppliedResult;
            QueryBuildResult queryResult = last != null
                    && last.query().equals(searchBox.text())
                    && last.sortMode() == sortMode
                    && last.sortDirection() == sortDirection
                            ? QueryBuildResult.results(
                                requestId,
                                last.query(),
                                last.sortMode(),
                                last.sortDirection(),
                                last.visibleResultCount(),
                                last.buckets(),
                                anchor
                            )
                            : buildQueryResult(
                                requestId,
                                index,
                                searchBox.text(),
                                sortMode,
                                sortDirection,
                                activeCategoryFilter,
                                quickFeatureFilter,
                                contentFocus,
                                contentFocusRole,
                                anchor
                            );
            applyQueryResult(queryResult, false);
        }

        private ScrollSnapshot scrollAnchorForCategory(VirtualResultCategory category) {
            int contentY = pageContentY();
            float headerSceneY = contentY + category.headerY();
            float currentY = scrollState().targetScrollY();
            float relativeY = headerSceneY - currentY;
            float nextHeaderY = headerYForCategory(category.stableKey());
            if (nextHeaderY < 0) {
                nextHeaderY = category.headerY();
            }
            return new ScrollSnapshot(scrollState().targetScrollX(), Math.max(0, contentY + nextHeaderY - relativeY));
        }

        private int headerYForCategory(String stableKey) {
            int y = sectionTitleOuterHeight;
            for (VirtualResultCategory existing : categories) {
                if (existing.stableKey().equals(stableKey)) {
                    return y + categoryInnerPadding;
                }
                y += categoryHeight(existing.records().size(), existing.collapsed()) + categoryGap;
            }
            return -1;
        }

        private @Nullable ResultCardAction actionAt(ResultHit hit, double localX, double localY) {
            return actionAt(hit.category(), hit.localIndex(), localX, localY);
        }

        private @Nullable ResultCardAction actionAt(
            VirtualResultCategory category,
            int localIndex,
            double localX,
            double localY
        ) {
            ActionOrigin origin = actionOrigin(category, localIndex);
            for (ResultCardAction action : ResultCardAction.buttons()) {
                int x = origin.x() + action.buttonIndex() * (resultCardActionButtonSize + resultCardActionButtonGap);
                if (localX >= x
                        && localX < x + resultCardActionButtonSize
                        && localY >= origin.y()
                        && localY < origin.y() + resultCardActionButtonSize) {
                    return action;
                }
            }
            return null;
        }

        private boolean isActionHovered(int x, int y, int mouseX, int mouseY) {
            return mouseX >= x
                    && mouseX < x + resultCardActionButtonSize
                    && mouseY >= y
                    && mouseY < y + resultCardActionButtonSize;
        }

        private boolean isCardPressed(ResultHit hit, @Nullable ResultCardAction action, int mouseX, int mouseY) {
            return isCardPressed(hit.category(), hit.localIndex(), action, mouseX, mouseY);
        }

        private boolean isCardPressed(
            VirtualResultCategory category,
            int localIndex,
            @Nullable ResultCardAction action,
            int mouseX,
            int mouseY
        ) {
            int globalIndex = category.globalOffset() + localIndex;
            if (pressedTarget == null || pressedTargetDragged || !pressedTarget.matches(globalIndex, action)) {
                return false;
            }
            ResultHit hovered = hitAt(mouseX, mouseY);
            return hovered != null
                    && hovered.globalIndex() == globalIndex
                    && actionAt(category, localIndex, mouseX, mouseY) == action;
        }

        private ActionOrigin actionOrigin(ResultHit hit) {
            return actionOrigin(hit.category(), hit.localIndex());
        }

        private ActionOrigin actionOrigin(VirtualResultCategory category, int localIndex) {
            if (viewMode == ViewMode.grid) {
                GridCell cell = gridCell(category, localIndex);
                return new ActionOrigin(
                    cell.x() + cell.width() - resultCardActionColumnWidth + resultCardActionButtonInset,
                    cell.y() + Math.max(0, (gridCardHeight - resultCardActionButtonSize) / 2)
                );
            }
            return new ActionOrigin(
                categoryCardsX() + categoryCardsWidth() - resultCardActionColumnWidth + resultCardActionButtonInset,
                cardY(category, localIndex) + Math.max(0, (listRowHeight - resultCardActionButtonSize) / 2)
            );
        }

        private ResultCard card(ResultHit hit) {
            return card(hit.category(), hit.localIndex());
        }

        private ResultCard card(VirtualResultCategory category, int localIndex) {
            int index = category.globalOffset() + localIndex;
            ResultCard cached = cardCache.get(index);
            if (cached == null) {
                cached = new ResultCard(index, category.records().get(localIndex).record());
                cardCache.put(index, cached);
            }
            return cached;
        }

        private VisibleRange visibleRange(LocalClip clip) {
            int localTop = clip.top();
            int localBottom = clip.bottom();
            int first = firstCategoryEndingAfter(localTop);
            int last = lastCategoryStartingBefore(localBottom);
            if (first < 0 || last < 0 || first > last) {
                return new VisibleRange(0, -1);
            }
            return new VisibleRange(first, last);
        }

        private int firstCategoryEndingAfter(int y) {
            int low = 0;
            int high = categories.size() - 1;
            int result = -1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                VirtualResultCategory category = categories.get(mid);
                if (category.y() + category.height() > y) {
                    result = mid;
                    high = mid - 1;
                } else {
                    low = mid + 1;
                }
            }
            return result;
        }

        private int lastCategoryStartingBefore(int y) {
            int low = 0;
            int high = categories.size() - 1;
            int result = -1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (categories.get(mid).y() < y) {
                    result = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            return result;
        }

        private int categoryAtY(int y) {
            int candidate = firstCategoryEndingAfter(y);
            if (candidate < 0) {
                return -1;
            }
            VirtualResultCategory category = categories.get(candidate);
            return y >= category.y() && y < category.y() + category.height() ? candidate : -1;
        }

        private VisibleRows visibleRows(VirtualResultCategory category, LocalClip clip) {
            if (category.collapsed()) {
                return new VisibleRows(0, -1);
            }
            int rowCount = viewMode == ViewMode.grid
                    ? (category.records().size() + gridBatchColumns - 1) / gridBatchColumns
                    : category.records().size();
            if (rowCount <= 0) {
                return new VisibleRows(0, -1);
            }
            int rowHeight = viewMode == ViewMode.grid ? gridCardHeight : listRowHeight;
            int rowGap = viewMode == ViewMode.grid ? gridGap : listRowGap;
            int cardsTop = category.cardsY();
            int cardsBottom = cardsTop + category.cardsHeight();
            if (clip.bottom() <= cardsTop || clip.top() >= cardsBottom) {
                return new VisibleRows(0, -1);
            }
            int localTop = Math.max(0, clip.top() - cardsTop);
            int localBottom = Math.min(category.cardsHeight(), clip.bottom() - cardsTop);
            if (localBottom <= localTop) {
                return new VisibleRows(0, -1);
            }
            int stride = rowHeight + rowGap;
            int first = Math.clamp(localTop / stride, 0, rowCount - 1);
            int last = Math.clamp((localBottom - 1) / stride, 0, rowCount - 1);
            return new VisibleRows(first, last);
        }

        private boolean intersects(LocalClip clip, int y, int height) {
            return y < clip.bottom() && y + height > clip.top();
        }

        private LocalClip localClip(SceneCanvas canvas) {
            var clip = canvas.currentClip();
            if (clip == null) {
                return pageScrollClip();
            }
            float[] origin = canvas.transformPointLocal(0, 0);
            int x = (int) Math.floor(origin[0]);
            int y = (int) Math.floor(origin[1]);
            if (!clip.intersects(x, y, width(), height())) {
                return new LocalClip(0, 0);
            }
            int top = Math.max(0, (int) Math.floor(clip.y() - origin[1]));
            int bottom = Math.min(height(), (int) Math.ceil(clip.bottom() - origin[1]));
            return new LocalClip(top, bottom);
        }

        private LocalClip pageScrollClip() {
            float scrollY = scrollState().scrollY();
            int viewportHeight = scrollState().viewportHeight();
            if (viewportHeight <= 0) {
                int topInset = scrollState().viewportInsetTop();
                int bottomInset = scrollState().viewportInsetBottom();
                viewportHeight = Math.max(0, DatabasePage.this.height() - topInset - bottomInset);
            }
            int contentY = pageContentY();
            int top = Math.max(0, (int) Math.floor(scrollY - contentY));
            int bottom = Math.min(height(), (int) Math.ceil(scrollY + viewportHeight - contentY));
            return new LocalClip(top, bottom);
        }

        private int pageContentY() {
            int y = 0;
            Widget current = this;
            while (current != null && current != DatabasePage.this) {
                y += current.pos().y();
                current = current.parent();
            }
            return y;
        }

        private int categoryHeight(int count) {
            return categoryHeight(count, false);
        }

        private int categoryHeight(int count, boolean collapsed) {
            if (collapsed) {
                return categoryInnerPadding * 2 + resultCategoryHeaderHeight;
            }
            return categoryInnerPadding * 2 + resultCategoryHeaderHeight + categoryHeaderGap + resultBatchHeight(count);
        }

        private int categoryToggleX() {
            return categoryInnerX()
                    + categoryInnerWidth()
                    - resultCategoryHeaderPaddingRight
                    - resultCategoryToggleSize;
        }

        private int categoryInnerX() {
            return categoryOuterPadding + categoryInnerPadding;
        }

        private int categoryInnerWidth() {
            return Math.max(0, width() - (categoryOuterPadding + categoryInnerPadding) * 2);
        }

        private int categoryCardsX() {
            return categoryInnerX();
        }

        private int categoryCardsWidth() {
            return categoryInnerWidth();
        }

        private int cardY(VirtualResultCategory category, int localIndex) {
            int row = viewMode == ViewMode.grid ? localIndex / gridBatchColumns : localIndex;
            int rowHeight = viewMode == ViewMode.grid ? gridCardHeight : listRowHeight;
            int rowGap = viewMode == ViewMode.grid ? gridGap : listRowGap;
            return category.cardsY() + row * (rowHeight + rowGap);
        }

        private GridCell gridCell(VirtualResultCategory category, int localIndex) {
            int cardWidth = Math
                    .max(1, (categoryCardsWidth() - Math.max(0, gridBatchColumns - 1) * gridGap) / gridBatchColumns);
            int column = localIndex % gridBatchColumns;
            int row = localIndex / gridBatchColumns;
            return new GridCell(
                categoryCardsX() + column * (cardWidth + gridGap),
                category.cardsY() + row * (gridCardHeight + gridGap),
                cardWidth
            );
        }

        private int listIndexAt(VirtualResultCategory category, double localY) {
            int row = (int) ((localY - category.cardsY()) / (listRowHeight + listRowGap));
            int yInRow = (int) (localY - category.cardsY() - row * (listRowHeight + listRowGap));
            return yInRow >= 0 && yInRow < listRowHeight ? row : -1;
        }

        private int gridIndexAt(VirtualResultCategory category, double localX, double localY) {
            int cardWidth = Math
                    .max(1, (categoryCardsWidth() - Math.max(0, gridBatchColumns - 1) * gridGap) / gridBatchColumns);
            int strideX = cardWidth + gridGap;
            int strideY = gridCardHeight + gridGap;
            int column = (int) ((localX - categoryCardsX()) / strideX);
            int row = (int) ((localY - category.cardsY()) / strideY);
            int xInCell = (int) (localX - categoryCardsX() - column * strideX);
            int yInCell = (int) (localY - category.cardsY() - row * strideY);
            if (column < 0
                    || column >= gridBatchColumns
                    || xInCell < 0
                    || xInCell >= cardWidth
                    || yInCell < 0
                    || yInCell >= gridCardHeight) {
                return -1;
            }
            return row * gridBatchColumns + column;
        }

        private record VirtualResultCategory(
            String stableKey,
            Component title,
            List<RecipeDatabaseResult> records,
            int globalOffset,
            int y,
            int height,
            boolean collapsed
        ) {
            private int headerY() {
                return y + categoryInnerPadding;
            }

            private int cardsY() {
                return headerY() + resultCategoryHeaderHeight + categoryHeaderGap;
            }

            private int cardsHeight() {
                return Math.max(0, height - categoryInnerPadding * 2 - resultCategoryHeaderHeight - categoryHeaderGap);
            }
        }

        private record ResultHit(VirtualResultCategory category, int localIndex) {
            private int globalIndex() {
                return category.globalOffset() + localIndex;
            }
        }

        private record VisibleRange(int firstCategory, int lastCategory) {}

        private record VisibleRows(int first, int last) {}

        private record LocalClip(int top, int bottom) {
            private boolean isEmpty() {
                return bottom <= top;
            }
        }

        private final class RenderPlan {
            private LocalClip clip = new LocalClip(0, 0);
            private int firstCategory;
            private int lastCategory;
            private int cardCount;
            private PlannedCard[] cards = createCardStorage(initialPlannedCardCapacity);

            private RenderPlan prepare(LocalClip clip) {
                this.clip = clip;
                this.cardCount = 0;
                VisibleRange range = visibleRange(clip);
                this.firstCategory = range.firstCategory();
                this.lastCategory = range.lastCategory();
                if (hasVisibleCategories()) {
                    collectVisibleCards();
                }
                return this;
            }

            private void collectVisibleCards() {
                for (int categoryIndex = firstCategory; categoryIndex <= lastCategory; categoryIndex++) {
                    VirtualResultCategory category = categories.get(categoryIndex);
                    VisibleRows rows = visibleRows(category, clip);
                    for (int row = rows.first(); row <= rows.last(); row++) {
                        int first = viewMode == ViewMode.grid ? row * gridBatchColumns : row;
                        int last = Math.min(
                            category.records().size() - 1,
                            viewMode == ViewMode.grid ? first + gridBatchColumns - 1 : first
                        );
                        for (int localIndex = first; localIndex <= last; localIndex++) {
                            add(category, localIndex);
                        }
                    }
                }
            }

            private void add(VirtualResultCategory category, int localIndex) {
                ensureCapacity(cardCount + 1);
                planCard(cards[cardCount++], category, localIndex);
            }

            private void ensureCapacity(int required) {
                if (required <= cards.length) {
                    return;
                }
                int oldLength = cards.length;
                int newLength = Math.max(required, oldLength + oldLength / 2);
                PlannedCard[] grown = createCardStorage(newLength);
                System.arraycopy(cards, 0, grown, 0, oldLength);
                cards = grown;
            }

            private PlannedCard[] createCardStorage(int size) {
                PlannedCard[] out = new PlannedCard[size];
                for (int i = 0; i < out.length; i++) {
                    out[i] = new PlannedCard();
                }
                return out;
            }

            private LocalClip clip() {
                return clip;
            }

            private boolean hasVisibleSectionHeader() {
                return false;
            }

            private boolean hasVisibleCategories() {
                return lastCategory >= firstCategory;
            }

            private boolean hasVisibleCards() {
                return cardCount > 0;
            }

            private int firstCategory() {
                return firstCategory;
            }

            private int lastCategory() {
                return lastCategory;
            }

            private int cardCount() {
                return cardCount;
            }

            private PlannedCard card(int index) {
                return cards[index];
            }
        }

        private final class PlannedCard {
            private @Nullable VirtualResultCategory category;
            private int localIndex;
            private @Nullable ResultCard card;
            private List<RecipeContent> outputs = List.of();
            private int x;
            private int y;
            private int width;
            private int height;
            private int slotX;
            private int slotY;
            private int slotLimit;
            private int slotGap;
            private int textX;
            private int textWidth;
            private int subtitleX;
            private int subtitleWidth;
            private int actionX;
            private int actionY;
            private int formulaBoxX;
            private int formulaBoxY;
            private int formulaBoxW;
            private int formulaBoxH;
            private int formulaSlotY;
            private int formulaInX;
            private int formulaInShown;
            private int formulaInOverflow;
            private int formulaArrowX;
            private int formulaArrowW;
            private int formulaOutX;
            private int formulaOutShown;
            private int formulaOutOverflow;

            private PlannedCard set(
                VirtualResultCategory category,
                int localIndex,
                ResultCard card,
                List<RecipeContent> outputs,
                int x,
                int y,
                int width,
                int height,
                int slotX,
                int slotY,
                int slotLimit,
                int slotGap,
                int textX,
                int textWidth,
                int actionX,
                int actionY,
                int formulaBoxX,
                int formulaBoxY,
                int formulaBoxW,
                int formulaBoxH,
                int formulaSlotY,
                int formulaInX,
                int formulaInShown,
                int formulaInOverflow,
                int formulaArrowX,
                int formulaArrowW,
                int formulaOutX,
                int formulaOutShown,
                int formulaOutOverflow
            ) {
                this.category = category;
                this.localIndex = localIndex;
                this.card = card;
                this.outputs = outputs;
                this.x = x;
                this.y = y;
                this.width = width;
                this.height = height;
                this.slotX = slotX;
                this.slotY = slotY;
                this.slotLimit = slotLimit;
                this.slotGap = slotGap;
                this.textX = textX;
                this.textWidth = textWidth;
                this.subtitleX = textX;
                this.subtitleWidth = textWidth;
                this.actionX = actionX;
                this.actionY = actionY;
                this.formulaBoxX = formulaBoxX;
                this.formulaBoxY = formulaBoxY;
                this.formulaBoxW = formulaBoxW;
                this.formulaBoxH = formulaBoxH;
                this.formulaSlotY = formulaSlotY;
                this.formulaInX = formulaInX;
                this.formulaInShown = formulaInShown;
                this.formulaInOverflow = formulaInOverflow;
                this.formulaArrowX = formulaArrowX;
                this.formulaArrowW = formulaArrowW;
                this.formulaOutX = formulaOutX;
                this.formulaOutShown = formulaOutShown;
                this.formulaOutOverflow = formulaOutOverflow;
                return this;
            }

            private void setSubtitleBounds(int sx, int sw) {
                this.subtitleX = sx;
                this.subtitleWidth = sw;
            }

            private VirtualResultCategory category() {
                return Objects.requireNonNull(category);
            }

            private int localIndex() {
                return localIndex;
            }

            private ResultCard card() {
                return Objects.requireNonNull(card);
            }

            private List<RecipeContent> outputs() {
                return outputs;
            }

            private int x() {
                return x;
            }

            private int y() {
                return y;
            }

            private int width() {
                return width;
            }

            private int height() {
                return height;
            }

            private int slotX() {
                return slotX;
            }

            private int slotY() {
                return slotY;
            }

            private int slotLimit() {
                return slotLimit;
            }

            private int slotGap() {
                return slotGap;
            }

            private int textX() {
                return textX;
            }

            private int textWidth() {
                return textWidth;
            }

            private int titleMaxWidth() {
                return textWidth;
            }

            private int subtitleX() {
                return subtitleX;
            }

            private int subtitleMaxWidth() {
                return subtitleWidth;
            }

            private int actionX() {
                return actionX;
            }

            private int actionY() {
                return actionY;
            }

            private boolean hasFormula() {
                return formulaBoxW > 0;
            }

            private int formulaBoxX() {
                return formulaBoxX;
            }

            private int formulaBoxY() {
                return formulaBoxY;
            }

            private int formulaBoxW() {
                return formulaBoxW;
            }

            private int formulaBoxH() {
                return formulaBoxH;
            }

            private int formulaSlotY() {
                return formulaSlotY;
            }

            private int formulaInX() {
                return formulaInX;
            }

            private int formulaInShown() {
                return formulaInShown;
            }

            private int formulaInOverflow() {
                return formulaInOverflow;
            }

            private int formulaArrowX() {
                return formulaArrowX;
            }

            private int formulaArrowW() {
                return formulaArrowW;
            }

            private int formulaOutX() {
                return formulaOutX;
            }

            private int formulaOutShown() {
                return formulaOutShown;
            }

            private int formulaOutOverflow() {
                return formulaOutOverflow;
            }
        }

        private final class ResultCard {
            private final int index;
            private final RecipeDatabaseRecord record;
            private final String shortLabel;
            private final String recipeIdLabel;
            private final String systemLabel;
            private final String systemTypeTag;
            private final @Nullable GridSpec gridSize;
            private final long energyAmount;
            private final long timeTicks;
            private final boolean hasChance;
            private final boolean hasGuaranteed;
            private final boolean hasPolicy;
            private final boolean hasDurability;
            private @Nullable List<RecipeContent> inputs;
            private @Nullable List<RecipeContent> outputs;
            private @Nullable RecipeContent preview;
            private int slotVisualLimit = Integer.MIN_VALUE;
            private RecipeContentVisual[] slotVisuals = new RecipeContentVisual[0];
            private int slotVisualCount;
            private int formulaInLimit = Integer.MIN_VALUE;
            private RecipeContentVisual[] formulaInVisuals = new RecipeContentVisual[0];
            private int formulaInCount;
            private int formulaOutLimit = Integer.MIN_VALUE;
            private RecipeContentVisual[] formulaOutVisuals = new RecipeContentVisual[0];
            private int formulaOutCount;
            private int fittedShortLabelWidth = Integer.MIN_VALUE;
            private String fittedShortLabel = "";
            private int fittedRecipeIdLabelWidth = Integer.MIN_VALUE;
            private String fittedRecipeIdLabel = "";
            private int fittedSystemLabelWidth = Integer.MIN_VALUE;
            private String fittedSystemLabel = "";
            private int highlightVersion = Integer.MIN_VALUE;
            private @Nullable String highlightSource;
            private List<int[]> highlightRanges = List.of();

            private ResultCard(int index, RecipeDatabaseRecord record) {
                this.index = index;
                this.record = record;
                this.shortLabel = shortRecipeLabel(record);
                this.recipeIdLabel = recipeLabel(record);
                this.systemLabel = DatabasePage.systemLabel(record);
                Namespace sysId = record.recipe().systemId();
                String sysPath = sysId.path();
                int lastSlash = sysPath.lastIndexOf('/');
                this.systemTypeTag = lastSlash >= 0 && lastSlash + 1 < sysPath.length()
                        ? sysPath.substring(lastSlash + 1)
                        : (!sysPath.isEmpty() ? sysPath : sysId.toString());
                RecipeProjection proj = record.projection();
                this.gridSize = proj == null ? null : proj.inputGrid();
                long energy = 0L;
                long ticks = 0L;
                boolean chance = false;
                if (proj != null) {
                    for (ProjectionSlot<InputContent> entry : proj.inputs()) {
                        InputContent content = entry.content();
                        if (content instanceof ValueContent<?> val) {
                            if (val.type() == CirrusTypes.Contents.energy) {
                                energy += val.amount();
                            } else if (val.type() == CirrusTypes.Contents.time) {
                                ticks += val.amount();
                            }
                        } else if (content.chance() < 0.999f) {
                            chance = true;
                        }
                    }
                    for (ProjectionSlot<OutputContent> entry : proj.outputs()) {
                        OutputContent content = entry.content();
                        if (content instanceof ValueContent<?> val) {
                            if (val.type() == CirrusTypes.Contents.energy) {
                                energy += val.amount();
                            } else if (val.type() == CirrusTypes.Contents.time) {
                                ticks += val.amount();
                            }
                        } else if (content.chance() < 0.999f) {
                            chance = true;
                        }
                    }
                }
                this.energyAmount = energy;
                this.timeTicks = ticks;
                this.hasChance = chance;
                this.hasGuaranteed = proj != null && proj.hasTag(ProjectionKeys.Tags.guaranteedOutput);
                this.hasPolicy = proj != null && !proj.localEffects().isEmpty();
                this.hasDurability = proj != null
                        && proj.inputs()
                                .anySatisfy(
                                    s -> s.content() instanceof ToolUsageContent
                                            || s.attributes().has(ProjectionKeys.durabilityCost)
                                            || s.tags().has(ProjectionKeys.Tags.durabilityTool)
                                            || s.attributes().has(ProjectionKeys.toolEnergyCost)
                                            || s.tags().has(ProjectionKeys.Tags.poweredTool)
                                );
            }

            private int index() {
                return index;
            }

            private RecipeDatabaseRecord record() {
                return record;
            }

            private String systemTypeTag() {
                return systemTypeTag;
            }

            private @Nullable GridSpec gridSize() {
                return gridSize;
            }

            private long energyAmount() {
                return energyAmount;
            }

            private long timeTicks() {
                return timeTicks;
            }

            private boolean hasChance() {
                return hasChance;
            }

            private boolean hasGuaranteed() {
                return hasGuaranteed;
            }

            private boolean hasPolicy() {
                return hasPolicy;
            }

            private boolean hasDurability() {
                return hasDurability;
            }

            private List<RecipeContent> inputs() {
                List<RecipeContent> current = inputs;
                if (current == null) {
                    current = ExecutionOverlayContentHelper.mergeStackedContents(inputPreviews(record.projection()));
                    inputs = current;
                }
                return current;
            }

            private List<RecipeContent> outputs() {
                List<RecipeContent> current = outputs;
                if (current == null) {
                    current = ExecutionOverlayContentHelper.mergeStackedContents(outputPreviews(record.projection()));
                    outputs = current;
                }
                return current;
            }

            private int inputCount() {
                return inputs().size();
            }

            private int outputCount() {
                return displayOutputs(this).size();
            }

            private RecipeContent preview() {
                RecipeContent current = preview;
                if (current == null) {
                    current = DatabasePage.preview(record.projection());
                    preview = current;
                }
                return current;
            }

            private void ensureSlotVisuals(int limit) {
                if (slotVisualLimit != limit) {
                    slotVisualLimit = limit;
                    List<RecipeContent> contents = displayOutputs(this);
                    int count = Math.min(contents.size(), Math.max(0, limit));
                    if (slotVisuals.length < count) {
                        slotVisuals = new RecipeContentVisual[count];
                    }
                    slotVisualCount = count;
                    for (int i = 0; i < count; i++) {
                        slotVisuals[i] = visualCache.visual(contents.get(i));
                    }
                    for (int i = count; i < slotVisuals.length; i++) {
                        slotVisuals[i] = null;
                    }
                }
            }

            private void ensureFormulaVisuals(int inLimit, int outLimit) {
                if (formulaInLimit != inLimit) {
                    formulaInLimit = inLimit;
                    List<RecipeContent> list = inputs();
                    int count = Math.min(list.size(), Math.max(0, inLimit));
                    if (formulaInVisuals.length < count) {
                        formulaInVisuals = new RecipeContentVisual[count];
                    }
                    formulaInCount = count;
                    for (int i = 0; i < count; i++) {
                        formulaInVisuals[i] = visualCache.visual(list.get(i));
                    }
                    for (int i = count; i < formulaInVisuals.length; i++) {
                        formulaInVisuals[i] = null;
                    }
                }
                if (formulaOutLimit != outLimit) {
                    formulaOutLimit = outLimit;
                    List<RecipeContent> list = displayOutputs(this);
                    int count = Math.min(list.size(), Math.max(0, outLimit));
                    if (formulaOutVisuals.length < count) {
                        formulaOutVisuals = new RecipeContentVisual[count];
                    }
                    formulaOutCount = count;
                    for (int i = 0; i < count; i++) {
                        formulaOutVisuals[i] = visualCache.visual(list.get(i));
                    }
                    for (int i = count; i < formulaOutVisuals.length; i++) {
                        formulaOutVisuals[i] = null;
                    }
                }
            }

            private void submitSlotVisuals(
                ContentRenderBatch batch,
                LocalClip clip,
                int limit,
                int x,
                int y,
                int gap
            ) {
                ensureSlotVisuals(limit);
                if (!intersects(clip, y, RecipeContentSlotWidget.slotSize)) {
                    return;
                }
                List<RecipeContent> outList = displayOutputs(this);
                int visible = RecipeContentSlotsWidget.visibleSlotCount(slotVisualCount, limit);
                int stride = RecipeContentSlotsWidget.slotSize + Math.max(0, gap);
                for (int i = 0; i < visible; i++) {
                    RecipeContent content = i < outList.size() ? outList.get(i) : RecipeContent.empty();
                    submitFormulaEntry(
                        batch,
                        content,
                        slotVisuals[i],
                        PresentationSide.output,
                        x + i * stride + RecipeContentSlotsWidget.slotBorder,
                        y + RecipeContentSlotsWidget.slotBorder
                    );
                }
            }

            private void submitFormulaVisuals(
                ContentRenderBatch batch,
                LocalClip clip,
                int inShown,
                int inX,
                int outShown,
                int outX,
                int y,
                int stride
            ) {
                if (!intersects(clip, y, RecipeContentSlotWidget.slotSize)) {
                    return;
                }
                ensureFormulaVisuals(inShown, outShown);
                List<RecipeContent> inList = inputs();
                int inVis = Math.min(formulaInCount, Math.max(0, inShown));
                for (int i = 0; i < inVis; i++) {
                    RecipeContent content = i < inList.size() ? inList.get(i) : RecipeContent.empty();
                    submitFormulaEntry(
                        batch,
                        content,
                        formulaInVisuals[i],
                        PresentationSide.input,
                        inX + i * stride + RecipeContentSlotsWidget.slotBorder,
                        y + RecipeContentSlotsWidget.slotBorder
                    );
                }
                List<RecipeContent> outList = displayOutputs(this);
                int outVis = Math.min(formulaOutCount, Math.max(0, outShown));
                for (int i = 0; i < outVis; i++) {
                    RecipeContent content = i < outList.size() ? outList.get(i) : RecipeContent.empty();
                    submitFormulaEntry(
                        batch,
                        content,
                        formulaOutVisuals[i],
                        PresentationSide.output,
                        outX + i * stride + RecipeContentSlotsWidget.slotBorder,
                        y + RecipeContentSlotsWidget.slotBorder
                    );
                }
            }

            private static void submitFormulaEntry(
                ContentRenderBatch batch,
                RecipeContent content,
                @Nullable RecipeContentVisual cachedVisual,
                PresentationSide side,
                int innerX,
                int innerY
            ) {
                if (content == RecipeContent.empty()) {
                    if (cachedVisual != null && cachedVisual.notEmpty()) {
                        batch.submitVisual(
                            cachedVisual,
                            innerX,
                            innerY,
                            RecipeContentSlotsWidget.contentSize,
                            RecipeContentSlotsWidget.contentSize,
                            RenderOptions.baseOnly
                        );
                    }
                    return;
                }
                PresentationContext ctx = PresentationContext.of(
                    DisplaySurface.slotList,
                    side,
                    false,
                    content.amount(),
                    content.chance()
                );
                ContentPresentation presentation = ContentPresentationRegistry.instance().resolve(content, ctx);
                if (cachedVisual != null && cachedVisual.notEmpty()) {
                    batch.submitVisual(
                        cachedVisual,
                        innerX,
                        innerY,
                        RecipeContentSlotsWidget.contentSize,
                        RecipeContentSlotsWidget.contentSize,
                        RenderOptions.baseOnly
                    );
                } else if (ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
                    batch.submitRecipeContent(
                        content,
                        innerX,
                        innerY,
                        RecipeContentSlotsWidget.contentSize,
                        RecipeContentSlotsWidget.contentSize,
                        RenderOptions.baseOnly
                    );
                }
                if (presentation.hasOverlays()) {
                    presentation.submitOverlays(
                        batch,
                        content,
                        innerX,
                        innerY,
                        RecipeContentSlotsWidget.contentSize,
                        RecipeContentSlotsWidget.contentSize,
                        ctx,
                        false
                    );
                }
            }

            private String shortLabel() {
                return shortLabel;
            }

            private String recipeIdLabel() {
                return recipeIdLabel;
            }

            private String systemLabel() {
                return systemLabel;
            }

            private String fittedShortLabel(Font font, int width) {
                if (fittedShortLabelWidth != width) {
                    fittedShortLabelWidth = width;
                    fittedShortLabel = fitText(font, shortLabel, width);
                }
                return fittedShortLabel;
            }

            private String fittedRecipeIdLabel(Font font, int width) {
                if (fittedRecipeIdLabelWidth != width) {
                    fittedRecipeIdLabelWidth = width;
                    fittedRecipeIdLabel = fitText(font, recipeIdLabel, width);
                }
                return fittedRecipeIdLabel;
            }

            private String fittedSystemLabel(Font font, int width) {
                if (fittedSystemLabelWidth != width) {
                    fittedSystemLabelWidth = width;
                    fittedSystemLabel = fitText(font, systemLabel, width);
                }
                return fittedSystemLabel;
            }

            /** Case-insensitive match ranges of the current query needles within a fitted label, cached per label. */
            private List<int[]> highlightRangesFor(String fittedLabel) {
                int version = matchNeedlesVersion;
                if (highlightVersion != version || !Objects.equals(highlightSource, fittedLabel)) {
                    highlightVersion = version;
                    highlightSource = fittedLabel;
                    highlightRanges = computeHighlightRanges(fittedLabel, matchNeedles);
                }
                return highlightRanges;
            }
        }

        private static List<int[]> computeHighlightRanges(String label, List<String> needles) {
            if (needles.isEmpty() || label == null || label.isEmpty()) {
                return List.of();
            }
            boolean[] hits = new boolean[label.length()];
            for (String needle : needles) {
                // regionMatches against the ORIGINAL label: case folding can
                // change string length, so ranges computed on a lowered copy
                // would not align with the rendered label
                int index = 0;
                while (index <= label.length() - needle.length()) {
                    if (label.regionMatches(true, index, needle, 0, needle.length())) {
                        Arrays.fill(hits, index, index + needle.length(), true);
                        index += needle.length();
                    } else {
                        index++;
                    }
                }
            }
            ArrayList<int[]> ranges = new ArrayList<>();
            int start = -1;
            for (int index = 0; index < hits.length; index++) {
                if (hits[index] && start < 0) {
                    start = index;
                } else if (!hits[index] && start >= 0) {
                    ranges.add(new int[]{start, index});
                    start = -1;
                }
            }
            if (start >= 0) {
                ranges.add(new int[]{start, hits.length});
            }
            return ranges;
        }

        private record GridCell(int x, int y, int width) {}

        private record ActionOrigin(int x, int y) {}

        private record ActionRenderState(int x, boolean hovered, boolean down) {}

        private record PressedResultCardTarget(
            int cardIndex,
            @Nullable ResultCardAction action,
            boolean openRecipeInCalculator
        ) {
            private boolean matches(int cardIndex, @Nullable ResultCardAction action) {
                return this.cardIndex == cardIndex && this.action == action;
            }
        }
    }

    private Widget contentPreviewRow(Component label, List<RecipeContent> contents) {
        WidgetGroup<Widget> row = new WidgetGroup<>();
        row.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(5),
            minWidth(0),
            minHeight(RecipeContentSlotWidget.slotSize + 4)
        );
        CirrusFittedTextWidget title = CirrusFittedTextWidget.muted(label);
        title.textPadding(1, 1);
        title.useStyle(widthOf(54), heightOf(RecipeContentSlotWidget.slotSize), flexShrink(0));
        row.addWidget(title);

        WidgetGroup<Widget> strip = new WidgetGroup<>();
        strip.useStyle(flexRow(), alignItemsCenter(), gap(3), flexGrow(1), minWidth(0));
        if (!contents.isEmpty()) {
            RecipeContentSlotsWidget slots = new RecipeContentSlotsWidget(contents).limit(detailContentSlotLimit).gap(3)
                    .slotBackground().decorated();
            slots.useStyle(flexShrink(0));
            strip.addWidget(slots);
        } else {
            CirrusFittedTextWidget empty = CirrusFittedTextWidget
                    .muted(CirrusLangs.Calculator.Database.empty.component());
            empty.useStyle(heightOf(RecipeContentSlotWidget.slotSize), flexGrow(1), minWidth(0));
            strip.addWidget(empty);
        }
        row.addWidget(strip);
        return row;
    }

    private Widget recipeContentPreviewGroups(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        @Nullable ProjectedRecipe projected
    ) {
        WidgetGroup<Widget> panel = detailSubPanel(
            (projected == null
                    ? CirrusLangs.Calculator.Database.candidatesOriginal
                    : CirrusLangs.Calculator.Database.candidatesProjected).component()
        );
        panel.useStyle(UIStyles.alignSelfFlexStart(), flexShrink(0));
        ExecutionRecipeLayoutPreviewWidget preview = ExecutionRecipeLayoutPreviewWidget
                .create(recipe, projection, projected);
        if (preview != null) {
            panel.addWidget(preview);
            return panel;
        }
        panel.addWidget(
            contentPreviewRow(
                CirrusLangs.Calculator.Database.detailInputs.component(),
                inputPreviews(projection, projected)
            )
        );
        panel.addWidget(
            contentPreviewRow(
                CirrusLangs.Calculator.Database.detailOutputs.component(),
                outputPreviews(projection, projected)
            )
        );
        return panel;
    }

    private boolean recipeContentPreviewHasContent(
        @Nullable RecipeProjection projection,
        @Nullable ProjectedRecipe projected
    ) {
        return !inputPreviews(projection, projected).isEmpty() || !outputPreviews(projection, projected).isEmpty();
    }

    private List<EffectRowData> changeRowsToData(List<ProjectionDisplayModel.ChangeRow> rows) {
        ArrayList<EffectRowData> out = new ArrayList<>(rows.size());
        for (ProjectionDisplayModel.ChangeRow row : rows) {
            out.add(toEffectRowData(row));
        }
        return List.copyOf(out);
    }

    private EffectRowData toEffectRowData(ProjectionDisplayModel.ChangeRow row) {
        if (row.isMeta() || row.address() == null) {
            String target = row.address() == null
                    ? Component.translatable("cirrus.ui.projection.recipe_target").getString()
                    : formatSlotShort(row.address());
            String summary = row.metaSummary() == null || row.metaSummary().isEmpty() ? row.badge() : row.metaSummary();
            String badge = row.badge() == null || row.badge().isEmpty() || row.badge().length() > 10 ? "META" : row.badge();
            ToIntFunction<CirrusPalette> badgeColor = switch (badge) {
                case "+TAG" -> CirrusPalette::costC;
                case "-TAG" -> CirrusPalette::diffRemoved;
                case "HINT" -> CirrusPalette::costH;
                default -> CirrusPalette::focusRing;
            };
            return new EffectRowData(
                SlotDiff.DiffStatus.unchanged,
                null,
                null,
                CirrusTextures.Icon.setting,
                Component.literal(target + " \u00b7 " + summary),
                Component.literal(formatShortEffectIds(row.effectIds())),
                Component.literal(badge),
                badgeColor,
                changeRowTooltip(row),
                changeRowRichTooltip(row)
            );
        }
        ProjectionDiffTemplate.DiffInput input = new ProjectionDiffTemplate.DiffInput(
            row.address(),
            row.status(),
            row.before(),
            row.after(),
            row.movedFrom(),
            row.badge()
        );
        ProjectionDiffTemplate template = ProjectionDiffTemplates.resolve(input);
        String source = formatShortEffectIds(row.effectIds());
        String detail = template.formatDetail(input);
        String subtitle = source.isEmpty() ? detail : detail.isEmpty() ? source : source + " \u00b7 " + detail;
        String badge = template.formatBadge(input);
        if (badge.isEmpty()) {
            badge = changeRowSummary(row);
        }
        return new EffectRowData(
            row.status(),
            row.before(),
            row.after(),
            changeRowActionIcon(row),
            Component.literal(template.formatHeader(input)),
            Component.literal(subtitle),
            Component.literal(badge),
            palette -> template.accentColor(input, palette),
            changeRowTooltip(row),
            changeRowRichTooltip(row)
        );
    }

    private void addEffectGroup(WidgetGroup<Widget> parent, Component title, List<EffectRowData> rows) {
        if (rows.isEmpty()) {
            return;
        }
        WidgetGroup<Widget> group = new WidgetGroup<>();
        group.useStyle(flexColumn(), gap(2), padding(2), widthOf(TaffyDimension.percent(1f)), minWidth(0));
        bindThemedSurface(group, "cirrus-section-flat", CirrusThemeTextures::flat);
        group.addWidget(detailGroupHeader(title, Component.literal(String.valueOf(rows.size()))));
        for (EffectRowData row : rows) {
            group.addWidget(effectRow(row));
        }
        parent.addWidget(group);
    }

    private Widget detailGroupHeader(Component title, Component count) {
        WidgetGroup<Widget> header = new WidgetGroup<>();
        header.useStyle(flexRow(), alignItemsCenter(), gap(3), heightOf(detailEffectGroupHeaderHeight), minWidth(0));
        bindThemedSurface(header, "cirrus-card", CirrusThemeTextures::cardHover);
        CirrusFittedTextWidget label = CirrusFittedTextWidget.primary(title);
        label.textPadding(4, 1);
        label.useStyle(flexGrow(1), heightOf(detailEffectGroupHeaderHeight), minWidth(0));
        header.addWidget(label);
        CirrusFittedTextWidget badge = CirrusFittedTextWidget.muted(count);
        badge.textPadding(2, 1);
        badge.useStyle(widthOf(24), heightOf(12), flexShrink(0));
        bindThemedSurface(badge, "cirrus-page", CirrusThemeTextures::inset);
        header.addWidget(badge);
        return header;
    }

    private Widget effectRow(EffectRowData data) {
        EffectRowWidget row = new EffectRowWidget(data);
        row.useStyle(
            flexRow(),
            alignItemsCenter(),
            gap(8),
            padding(5, 7),
            boxSizingBorderBox(),
            widthOf(TaffyDimension.percent(1f)),
            minHeight(detailEffectRowHeight),
            minWidth(0),
            overflow(Overflow.HIDDEN),
            flexShrink(0)
        );
        bindThemedSurface(row, "cirrus-card", CirrusThemeTextures::cardSurface);
        row.addWidget(effectVisualStrip(data));
        row.addWidget(new EffectTextBlockWidget(data.title(), data.subtitle()));

        CirrusFittedTextWidget deltaBadge = new CirrusFittedTextWidget(data.summary(), data.color())
                .align(CirrusFittedTextWidget.Align.center);
        deltaBadge.textPadding(6, 1);
        deltaBadge.useStyle(minWidth(44), maxWidth(88), heightOf(16), flexShrink(0));
        bindThemedSurface(deltaBadge, "cirrus-page", CirrusThemeTextures::inset);
        row.addWidget(deltaBadge);

        return row;
    }

    /**
     * Self-measuring two-tier wrapped text block (title + muted attribution/transition subtitle).
     *
     * <p>Unlike bare {@link CirrusWrappedTextWidget} (which does not self-measure Taffy height),
     * this widget always reserves exact wrapped line height so title and subtitle never overlap
     * and long descriptions expand cleanly across multiple lines.
     */
    private static final class EffectTextBlockWidget extends Widget {
        private static final int lineH = 10;
        private static final int blockGap = 3;
        private final String title;
        private final String subtitle;
        private int laidOutWidth = -1;
        private int currentHeight;

        private EffectTextBlockWidget(Component title, Component subtitle) {
            this.title = title.getString();
            this.subtitle = subtitle.getString();
            this.currentHeight = estimateHeight(280);
            useStyle(flexGrow(1), flexShrink(1), minWidth(0), heightOf(currentHeight));
        }

        private int estimateHeight(int availableWidth) {
            int maxChars = Math.max(14, availableWidth / 6);
            int titleLines = title.isEmpty() ? 0 : Math.max(1, (title.length() + maxChars - 1) / maxChars);
            int subLines = subtitle.isEmpty() ? 0 : Math.max(1, (subtitle.length() + maxChars - 1) / maxChars);
            int total = titleLines * lineH + subLines * lineH;
            if (titleLines > 0 && subLines > 0) {
                total += blockGap;
            }
            return Math.max(lineH, total);
        }

        private static List<String> wrapLines(Font font, String text, int maxWidth) {
            if (text.isEmpty()) {
                return List.of();
            }
            int limit = Math.max(24, maxWidth);
            List<String> out = new ArrayList<>();
            int start = 0;
            int len = text.length();
            while (start < len) {
                while (start < len && text.charAt(start) == ' ') {
                    start++;
                }
                if (start >= len) {
                    break;
                }
                if (font.width(text.substring(start)) <= limit) {
                    out.add(text.substring(start));
                    break;
                }
                int end = start;
                int lastBreak = -1;
                while (end < len) {
                    char c = text.charAt(end);
                    if (font.width(text.substring(start, end + 1)) > limit) {
                        break;
                    }
                    if (c == ' ' || c == '/' || c == ':' || c == '_' || c == '\u00b7') {
                        lastBreak = end + 1;
                    }
                    end++;
                }
                if (end == start) {
                    end = Math.min(len, start + 1);
                } else if (lastBreak > start && end < len) {
                    end = lastBreak;
                }
                String line = text.substring(start, end).trim();
                if (!line.isEmpty()) {
                    out.add(line);
                }
                start = end;
            }
            return out.isEmpty() ? List.of(text) : out;
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            int w = width();
            int h = height();
            if (w <= 4 || h <= 0) {
                return;
            }
            Font font = canvas.font();
            List<String> titleLines = wrapLines(font, title, w);
            List<String> subLines = wrapLines(font, subtitle, w);
            int needed = titleLines.size() * lineH
                    + subLines.size() * lineH
                    + (!titleLines.isEmpty() && !subLines.isEmpty() ? blockGap : 0);
            needed = Math.max(lineH, needed);
            if (laidOutWidth != w || needed != currentHeight) {
                laidOutWidth = w;
                if (needed != currentHeight) {
                    currentHeight = needed;
                    useStyle(flexGrow(1), flexShrink(1), minWidth(0), heightOf(currentHeight));
                }
            }
            CirrusPalette palette = CirrusUiTheme.palette(this);
            int y = Math.max(0, (h - needed) / 2);
            int titleInk = palette.textPrimary();
            for (String line : titleLines) {
                ChromeText.draw(canvas, Component.literal(line), 0, y, titleInk);
                y += lineH;
            }
            if (!titleLines.isEmpty() && !subLines.isEmpty()) {
                y += blockGap;
            }
            int subInk = palette.textMuted();
            for (String line : subLines) {
                ChromeText.draw(canvas, Component.literal(line), 0, y, subInk);
                y += lineH;
            }
        }
    }

    /**
     * Effect diff row using {@link OreUiTooltipProvider} in the Workbench shell (never stacking a
     * vanilla {@link Tooltip} over child {@link RecipeContentSlotWidget} rich tooltips).
     */
    private static final class EffectRowWidget extends WidgetGroup<Widget> implements OreUiTooltipProvider {
        private final EffectRowData data;

        private EffectRowWidget(EffectRowData data) {
            this.data = data;
            onHoverTooltip((mouseX, mouseY) -> {
                if (CirrusUiTheme.shellContext(this) != null) {
                    return null;
                }
                return data.tooltip();
            });
        }

        @Override
        public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
            if (CirrusUiTheme.shellContext(this) != null) {
                return null;
            }
            return super.hoverTooltip(mouseX, mouseY);
        }

        @Override
        public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
            return data.richTooltip();
        }
    }

    private Widget effectVisualStrip(EffectRowData data) {
        RecipeContent before = data.before();
        RecipeContent after = data.after();
        if (before instanceof ValueContent<?> || after instanceof ValueContent<?>) {
            return new ValueDiffVisualWidget(before, after);
        }
        WidgetGroup<Widget> strip = new WidgetGroup<>();
        if (data.status() == SlotDiff.DiffStatus.moved || before == null || after == null) {
            strip.useStyle(
                flexRow(),
                alignItemsCenter(),
                gap(4),
                widthOf(56),
                heightOf(22),
                flexShrink(0)
            );
            if (data.status() == SlotDiff.DiffStatus.moved && after != null) {
                strip.addWidget(new DiffSignWidget("\u2192", CirrusPalette::costP));
                strip.addWidget(effectSlot(after));
                return strip;
            }
            if (before == null && after != null) {
                strip.addWidget(new DiffSignWidget("+", CirrusPalette::diffAdded));
                strip.addWidget(effectSlot(after));
                return strip;
            }
            if (before != null && after == null) {
                strip.addWidget(new DiffSignWidget("\u2212", CirrusPalette::diffRemoved));
                strip.addWidget(effectSlot(before));
                return strip;
            }
            strip.addWidget(new TextureIconWidget(data.actionIcon(), 14));
            return strip;
        }
        strip.useStyle(
            flexRow(),
            alignItemsCenter(),
            justifyCenter(),
            gap(2),
            widthOf(56),
            heightOf(22),
            flexShrink(0)
        );
        strip.addWidget(effectSlot(before));
        strip.addWidget(new SleekArrowWidget(16, 18));
        strip.addWidget(effectSlot(after));
        return strip;
    }

    /**
     * Left-aligned OreUI action sign chip ({@code +}, {@code −}, {@code →}) matching
     * {@link ProjectionDiffTemplates#drawUnaryActionGlyph} for visual consistency across the
     * pipeline visualizer and Database diff list.
     */
    private static final class DiffSignWidget extends Widget {
        private final String symbol;
        private final ToIntFunction<CirrusPalette> color;

        private DiffSignWidget(String symbol, ToIntFunction<CirrusPalette> color) {
            this.symbol = symbol;
            this.color = color;
            useStyle(sizeOf(13, 18), marginLeft(3), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            CirrusPalette palette = CirrusUiTheme.palette(this);
            ProjectionDiffTemplates.drawUnaryActionGlyph(
                canvas,
                symbol,
                0,
                0,
                height(),
                color.applyAsInt(palette),
                palette
            );
        }
    }

    /**
     * Compact telemetry visual for {@link ValueContent} rows inside the Database diff breakdown:
     * renders the value type emblem, unit tag, and proportional before→after mini bar instead of
     * empty item slots.
     */
    private static final class ValueDiffVisualWidget extends Widget {
        private final @Nullable RecipeContent before;
        private final @Nullable RecipeContent after;

        private ValueDiffVisualWidget(@Nullable RecipeContent before, @Nullable RecipeContent after) {
            this.before = before;
            this.after = after;
            useStyle(sizeOf(56, 26), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            ValueContent<?> primary = after instanceof ValueContent<?> va
                    ? va
                    : (before instanceof ValueContent<?> vb ? vb : null);
            if (primary == null || width() <= 8 || height() <= 8) {
                return;
            }
            CirrusPalette palette = CirrusUiTheme.palette(this);
            var theme = CirrusUiTheme.mode(this);
            ValueTypeVisual visual = ValueTypeVisualRegistry.resolve(primary.type());
            int accent = visual.accentColor(palette);
            boolean dark = OreUiPaint.isDark(palette);

            int w = width();
            int h = height();
            canvas.fill(0, 0, w, h, OreUiPaint.withAlpha(accent, dark ? 0.14f : 0.10f));
            canvas.strokeRect(0, 0, w, h, OreUiPaint.withAlpha(accent, 0.68f), 1);
            canvas.fill(0, 0, 2, h, accent);

            ValueTypeGaugeRenderer.drawIcon(canvas, visual, 6, 4, 9, accent, theme, 1.0f);
            Component unitComp = Component.literal(visual.unit());
            int ink = dark ? OreUiPaint.lighten(accent, 0.28f) : accent;
            ChromeText.drawFitted(canvas, unitComp, 18, 4, Math.max(10, w - 21), ink);

            int barX = 5;
            int barW = Math.max(10, w - 9);
            if (before instanceof ValueContent<?> vb && after instanceof ValueContent<?> va) {
                long bAmt = Math.max(0L, vb.amount());
                long aAmt = Math.max(0L, va.amount());
                long maxAmt = Math.max(1L, Math.max(bAmt, aAmt));
                float bFrac = Math.max(0.08f, Math.min(1.0f, (float) bAmt / (float) maxAmt));
                float aFrac = Math.max(0.08f, Math.min(1.0f, (float) aAmt / (float) maxAmt));
                canvas.fill(barX, h - 9, barW, 2, OreUiPaint.meterTrack(palette));
                canvas.fill(
                    barX,
                    h - 9,
                    Math.max(2, Math.round(barW * bFrac)),
                    2,
                    OreUiPaint.withAlpha(palette.textMuted(), 0.78f)
                );
                ValueTypeGaugeRenderer.drawSegmentedBar(canvas, barX, h - 6, barW, 3, aFrac, accent, palette, 1.0f);
            } else {
                float frac = visual.gaugeFraction(Math.max(0L, primary.amount()));
                ValueTypeGaugeRenderer.drawSegmentedBar(canvas, barX, h - 7, barW, 4, frac, accent, palette, 1.0f);
            }
        }
    }

    private static final class SleekArrowWidget extends Widget {
        private SleekArrowWidget(int w, int h) {
            useStyle(sizeOf(w, h), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            if (width() <= 4 || height() <= 4) {
                return;
            }
            OreUiRecipeGrid.drawRecipeArrow(canvas, 1, width() - 1, height() / 2, CirrusUiTheme.palette(this), false);
        }
    }

    private Widget effectSlot(RecipeContent content) {
        RecipeContentSlotWidget slot = new RecipeContentSlotWidget(content).slotBackground().decorated();
        slot.useStyle(sizeOf(RecipeContentSlotWidget.slotSize, RecipeContentSlotWidget.slotSize), flexShrink(0));
        return slot;
    }

    private record EffectRowData(
        SlotDiff.DiffStatus status,
        @Nullable RecipeContent before,
        @Nullable RecipeContent after,
        SizedTexture actionIcon,
        Component title,
        Component subtitle,
        Component summary,
        ToIntFunction<CirrusPalette> color,
        Tooltip tooltip,
        OreUiRichTooltip richTooltip
    ) {}

    private void activateRecipeCard(RecipeDatabaseRecord record, ResultCardAction action, boolean clickSound) {
        activateRecipeCard(record, action, isShiftDown(), clickSound);
    }

    private void activateRecipeCard(
        RecipeDatabaseRecord record,
        ResultCardAction action,
        boolean openRecipeInCalculator,
        boolean clickSound
    ) {
        switch (action) {
            case setCalculatorTarget -> activateCalculatorRecipeAction(record, openRecipeInCalculator);
            case setExecutionTarget -> activateExecutionRecipeAction(record, openRecipeInCalculator);
        }
        if (clickSound) {
            CirrusUiSound.playClickSound();
        }
    }

    private void activateCalculatorRecipeAction(RecipeDatabaseRecord record, boolean openRecipeInCalculator) {
        CalculatorTargetRecipeState.set(record.recipe(), 1);
        WorkbenchShellContext shell = CirrusUiTheme.shellContext(this);
        if (shell != null) {
            var demands = CalculatorTargetRecipeState.currentDemands();
            CalculatorTargetRecipeState.markConsumed();
            if (!demands.isEmpty()) {
                shell.setTargets(demands, record.recipe());
                if (openRecipeInCalculator) {
                    shell.setMode(WorkbenchMode.planner);
                }
            }
            return;
        }
        if (openRecipeInCalculator) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.setScreen(new CalculatorScreen());
            }
        }
    }

    private void activateExecutionRecipeAction(RecipeDatabaseRecord record, boolean openExecutionOverlay) {
        ExecutionTargetRecipeState.setWithAutoPlan(record.recipe(), 1);
        ExecutionOverlayOpenState.setOpen(true);
        if (openExecutionOverlay) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.screen != null) {
                mc.setScreen(null);
            }
        }
    }

    private Tooltip recipeActionTooltip(RecipeDatabaseRecord record, ResultCardAction action) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitleText(shortRecipeLabel(record)));
        tooltip.add(ExecutionOverlayUi.tooltipBody(action.labelEntry()));
        switch (action) {
            case setCalculatorTarget -> appendCalculatorActionTooltip(tooltip);
            case setExecutionTarget ->
                tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.actionSetExecutionDesc));
        }
        return tooltip;
    }

    private static void appendCalculatorActionTooltip(Tooltip tooltip) {
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.actionSetCalculatorDesc));
        tooltip.add(Component.empty());
        tooltip.add(keyUsage(null, CirrusLangs.Calculator.Database.shortcutSetCalculatorTarget.component()));
        tooltip.add(
            Component.literal("[Shift + Click] ").append(CirrusLangs.Calculator.Database.shortcutOpenCalculator.component())
        );
    }

    private Tooltip recipeTooltip(RecipeDatabaseRecord record) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitleText(shortRecipeLabel(record)));

        ProjectionResult result = projectionResult(record.projection());
        ProjectedRecipe projected = result == null ? null : result.projectedRecipe();
        RecipeContent previewContent = ExecutionRecipeTooltipPreview
                .firstPreviewContent(record.projection(), projected);
        TooltipStack<?> stack = ExecutionOverlayContentHelper.tooltipStack(previewContent);
        if (stack != null) {
            tooltip.setStack(stack);
        }

        TooltipComponent preview = ExecutionRecipeTooltipPreview
                .create(record.recipe(), record.projection(), projected);
        if (preview != null) {
            tooltip.add(preview);
        }
        appendScreeningMarker(tooltip, record);
        tooltip.add(Component.empty());
        tooltip.add(keyUsage(null, CirrusLangs.Calculator.Database.shortcutDefaultClick.component()));
        return tooltip;
    }

    /**
     * Marks recipes that the recipe screening classified: exclusion tags mean
     * "kept for browsing, excluded from planning", advisory tags mean
     * "deprioritized during planning".
     */
    private static void appendScreeningMarker(Tooltip tooltip, RecipeDatabaseRecord record) {
        boolean excluded = false;
        boolean advisory = false;
        for (String tag : record.searchDocument().rawText(CirrusSearchFields.tag)) {
            CanonicalRecipeTag cTag = CanonicalRecipeTag.fromIdOrNull(tag);
            if (cTag == null) {
                continue;
            }
            if (cTag.isExcludedByDefault()) {
                excluded = true;
            } else
                if (cTag.isDiscouragedByDefault()
                        || cTag.isLastResortByDefault()
                        || cTag == CanonicalRecipeTag.resourceGeneration) {
                            advisory = true;
                        }
        }
        if (excluded) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.screeningExcluded));
        } else if (advisory) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.screeningAdvisory));
        }
    }

    private static boolean isShiftDown() {
        try {
            return Screen.hasShiftDown();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static MutableComponent keyUsage(@Nullable KeyMapping keyMapping, Component usage) {
        Component key = keyMapping == null
                ? InputConstants.Type.MOUSE.getOrCreate(0).getDisplayName()
                : keyMapping.getTranslatedKeyMessage();
        return Component.empty().append(Component.literal("[").withColor(ExecutionOverlayUi.tooltipTextSecondary))
                .append(key.copy().withColor(ExecutionOverlayUi.tooltipAccent))
                .append(Component.literal("] ").withColor(ExecutionOverlayUi.tooltipTextSecondary))
                .append(usage.copy().withColor(ExecutionOverlayUi.tooltipTextSecondary));
    }

    private void appendEffectPreview(RichTooltipComponent.Builder builder, @Nullable ProjectionResult result) {
        if (result == null) {
            return;
        }
        builder.gap(2);
        builder.section(ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effects), ExecutionOverlayUi.warning);
        var rows = result.toDisplayModel().changeRows();
        if (rows.isEmpty()) {
            builder.text(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectsNone),
                ExecutionOverlayUi.tooltipTextSecondary,
                false
            );
            return;
        }
        int shown = 0;
        for (ProjectionDisplayModel.ChangeRow row : rows) {
            if (shown >= tooltipEffectLimit) {
                break;
            }
            if (row.isMeta()) {
                continue;
            }
            RecipeContent content = row.after() != null ? row.after() : row.before();
            if (content == null) {
                continue;
            }
            builder.contentIconText(
                content,
                changeRowColor(row).applyAsInt(CirrusUiTheme.palette(this)),
                changeRowLabel(row),
                ExecutionOverlayUi.tooltipTextPrimary,
                formatEffectIds(row.effectIds()),
                ExecutionOverlayUi.tooltipTextSecondary
            );
            shown++;
        }
        int remaining = Math.max(0, rows.size() - shown);
        if (remaining > 0) {
            builder.text(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectsMore, remaining),
                ExecutionOverlayUi.tooltipTextSecondary,
                false
            );
        }
    }

    private void addStatus(Component text, ToIntFunction<CirrusPalette> color) {
        results.addWidget(CirrusText.label(text, color));
    }

    private void clearResults() {
        results.clear();
        visibleResultCount = 0;
        indexProgressStatusLabel = null;
        indexProgressStatusText = "";
    }

    private void deferAfterMouseDispatch(Runnable action) {
        if (action == null) {
            return;
        }
        if (!lifecycle().mounted()) {
            action.run();
            return;
        }
        scene().delay(1, () -> {
            if (lifecycle().mounted()) {
                action.run();
            }
        });
    }

    private List<RecipeDatabaseResult> sort(List<RecipeDatabaseResult> matches) {
        return sort(matches, sortMode, sortDirection);
    }

    private static List<RecipeDatabaseResult> sort(
        List<RecipeDatabaseResult> matches,
        SortMode sortMode,
        SortDirection sortDirection
    ) {
        int size = matches.size();
        if (size < 2) {
            return matches;
        }
        // Sort keys are extracted once per record (recipe id resolution can be
        // expensive) instead of once per comparison.
        record SortKeys(
            RecipeDatabaseResult result,
            int matchScore,
            String k1,
            @Nullable String k2,
            @Nullable String k3
        ) {}
        SortKeys[] decorated = new SortKeys[size];
        ConcurrentHashMap<Namespace, String> systemGroupCache = sortMode == SortMode.system
                ? new ConcurrentHashMap<>(64)
                : null;
        ConcurrentHashMap<Namespace, String> systemLabelCache = sortMode == SortMode.system
                ? new ConcurrentHashMap<>(64)
                : null;
        CirrusUiAsync.parallelFor(size, index -> {
            RecipeDatabaseResult result = matches.get(index);
            RecipeDatabaseRecord record = result.record();
            decorated[index] = switch (sortMode) {
                case relevance ->
                    new SortKeys(result, result.matchScore(), recipeLabelLower(record), null, null);
                case name -> new SortKeys(result, 0, recipeLabelLower(record), null, null);
                case database -> new SortKeys(
                    result,
                    0,
                    record.database().name().toLowerCase(Locale.ROOT),
                    recipeLabelLower(record),
                    null
                );
                case system -> {
                    Namespace sysId = record.recipe().systemId();
                    String grp = Objects.requireNonNull(systemGroupCache, "systemGroupCache")
                            .computeIfAbsent(sysId, ignored -> systemGroupKey(record));
                    String lbl = Objects.requireNonNull(systemLabelCache, "systemLabelCache")
                            .computeIfAbsent(sysId, ignored -> systemLabel(record));
                    yield new SortKeys(result, 0, grp, lbl, recipeLabelLower(record));
                }
            };
        });
        Comparator<SortKeys> comparator = switch (sortMode) {
            case relevance -> Comparator.comparingInt(SortKeys::matchScore).reversed().thenComparing(SortKeys::k1);
            case name -> Comparator.comparing(SortKeys::k1);
            case database -> Comparator.comparing(SortKeys::k1).thenComparing(SortKeys::k2);
            case system -> Comparator.comparing(SortKeys::k1).thenComparing(SortKeys::k2).thenComparing(SortKeys::k3);
        };
        if (sortDirection == SortDirection.descending) {
            comparator = comparator.reversed();
        }
        if (size >= 8192) {
            Arrays.parallelSort(decorated, comparator);
        } else {
            Arrays.sort(decorated, comparator);
        }
        RecipeDatabaseResult[] sorted = new RecipeDatabaseResult[size];
        for (int i = 0; i < size; i++) {
            sorted[i] = decorated[i].result();
        }
        return Collections.unmodifiableList(Arrays.asList(sorted));
    }

    private static String recipeLabelLower(RecipeDatabaseRecord record) {
        String raw = recipeLabel(record);
        for (int i = 0, len = raw.length(); i < len; i++) {
            char c = raw.charAt(i);
            if (c >= 'A' && c <= 'Z' || c >= 0x80) {
                return raw.toLowerCase(Locale.ROOT);
            }
        }
        return raw;
    }

    private void toggleViewMode() {
        if (!browserChromeVisible()) {
            return;
        }
        rememberScrollPosition();
        viewMode = viewMode == ViewMode.grid ? ViewMode.list : ViewMode.grid;
        syncControls();
        requestApplyQueryWithSavedScroll();
    }

    private void cycleSortMode() {
        if (!browserChromeVisible()) {
            return;
        }
        rememberScrollPosition();
        sortMode = switch (sortMode) {
            case relevance -> SortMode.name;
            case name -> SortMode.database;
            case database -> SortMode.system;
            case system -> SortMode.relevance;
        };
        syncControls();
        requestApplyQueryWithSavedScroll();
    }

    private void toggleSortDirection() {
        if (!browserChromeVisible()) {
            return;
        }
        rememberScrollPosition();
        sortDirection = sortDirection == SortDirection.ascending ? SortDirection.descending : SortDirection.ascending;
        syncControls();
        requestApplyQueryWithSavedScroll();
    }

    private void syncControls() {
        if (!browserChromeVisible()) {
            syncProjectionDetailChrome();
            return;
        }
        toolbar.useStyle(displayFlex());
        toolbar.setVisible(true).setActive(true).setInteractive(true);
        syncWidget(searchBox, true, true);
        syncWidget(databaseChoice, true, true);
        syncToolbarButton(createDatabaseButton, true, true);
        syncToolbarButton(viewButton, true, true);
        syncToolbarButton(sortButton, true, true);
        syncToolbarButton(sortDirectionButton, true, true);
        sortButton.icon(sortMode.icon(), sortMode.hoverIcon());
        syncCreateDatabaseButtonIcon();
        databaseChoice.value(activeDatabaseId);
        boolean editable = activeDatabaseEditable();
        syncToolbarButton(sourcesButton, editable, databaseScopedIndex && !systems.isEmpty());
        boolean canDelete = editable;
        syncToolbarButton(deleteDatabaseButton, editable, canDelete);
        boolean confirmDelete = canDelete && deleteConfirmPendingForActive();
        syncDeleteConfirmPopup(confirmDelete);
        updateCreateDatabaseConfirmState();
        refreshCreateDatabaseTooltipIfHovered();
        refreshViewTooltipIfHovered();
        refreshSortTooltipIfHovered();
        refreshSortDirectionTooltipIfHovered();
    }

    private boolean browserChromeVisible() {
        return pageChrome.browserToolbar()
                && !(selectedRecipeDetail != null && detailOrigin == RecipeDetailOrigin.plannerProjection);
    }

    private void syncProjectionDetailChrome() {
        createDatabaseEditorOpen = false;
        pendingDeleteDatabaseId = null;
        sourcesPageOpen = false;
        selectedSystemRecipeSource = null;
        syncWidget(toolbar, false, false);
        syncWidget(searchBox, false, false);
        syncWidget(databaseChoice, false, false);
        syncToolbarButton(createDatabaseButton, false, false);
        syncWidget(createDatabaseEditor, false, false);
        syncWidget(createDatabaseNameField, false, false);
        syncToolbarButton(confirmCreateDatabaseButton, false, false);
        syncToolbarButton(deleteDatabaseButton, false, false);
        syncToolbarButton(sourcesButton, false, false);
        syncToolbarButton(viewButton, false, false);
        syncToolbarButton(sortButton, false, false);
        syncToolbarButton(sortDirectionButton, false, false);
        syncDeleteConfirmPopup(false);
        updateCreateDatabaseConfirmState();
    }

    private static void syncToolbarButton(CirrusButtonWidget button, boolean visible, boolean enabled) {
        boolean active = visible && enabled;
        button.enabled(active);
        button.useStyle(visible ? displayDefault() : displayNone());
        button.setVisible(visible).setActive(active).setInteractive(active);
    }

    private static void syncWidget(Widget widget, boolean visible, boolean active) {
        widget.useStyle(visible ? displayDefault() : displayNone());
        widget.setVisible(visible).setActive(active).setInteractive(active);
    }

    private void syncDeleteConfirmPopup(boolean visible) {
        if (visible) {
            openDeleteConfirmPopover();
        } else {
            scheduleCloseDeleteConfirmPopover();
        }
    }

    private void toggleCreateDatabaseEditor() {
        if (!browserChromeVisible()) {
            return;
        }
        setCreateDatabaseEditorOpen(!createDatabaseEditorOpen);
    }

    private void setCreateDatabaseEditorOpen(boolean open) {
        if (!browserChromeVisible()) {
            open = false;
        }
        boolean changed = createDatabaseEditorOpen != open;
        createDatabaseEditorOpen = open;
        syncCreateDatabaseButtonIcon();
        createDatabaseEditor.useStyle(open ? displayFlex() : displayNone());
        createDatabaseEditor.setVisible(open).setActive(open).setInteractive(open);
        createDatabaseNameField.setVisible(open).setActive(open).setInteractive(open);
        confirmCreateDatabaseButton.setVisible(open).setActive(open).setInteractive(open);
        syncWidget(databaseChoice, browserChromeVisible(), browserChromeVisible());
        if (open && changed) {
            createDatabaseNameField.setText("");
            if (createDatabaseNameField.lifecycle().mounted()) {
                createDatabaseNameField.scene().requestFocus(createDatabaseNameField);
            }
        } else if (createDatabaseNameField.lifecycle().mounted() && createDatabaseNameField.focused()) {
            createDatabaseNameField.scene().requestUnfocus(createDatabaseNameField);
        }
        updateCreateDatabaseConfirmState();
        refreshCreateDatabaseTooltipIfHovered();
    }

    private void syncCreateDatabaseButtonIcon() {
        if (createDatabaseEditorOpen) {
            createDatabaseButton.icon(CirrusTextures.Icon.Small.minus, CirrusTextures.Icon.Small.minusSelected);
        } else {
            createDatabaseButton.icon(CirrusTextures.Icon.Small.plus, CirrusTextures.Icon.Small.plusSelected);
        }
    }

    private void updateCreateDatabaseConfirmState() {
        confirmCreateDatabaseButton.enabled(createDatabaseEditorOpen && hasPendingDatabaseName());
    }

    private boolean hasPendingDatabaseName() {
        return !createDatabaseNameField.text().strip().isEmpty();
    }

    private void confirmCreateDatabase() {
        if (!browserChromeVisible()) {
            return;
        }
        String name = createDatabaseNameField.text().strip();
        if (name.isEmpty()) {
            updateCreateDatabaseConfirmState();
            return;
        }
        if (createDatabase(name)) {
            setCreateDatabaseEditorOpen(false);
        }
    }

    private boolean createDatabase(String name) {
        if (!browserChromeVisible()) {
            return false;
        }
        rememberScrollPosition();
        RecipeDatabaseWorkspace next;
        if (repository != null) {
            try {
                next = repository.createDatabase(name);
            } catch (IOException ignored) {
                return false;
            }
        } else {
            next = workspace.withNewDatabase(name);
        }
        workspace = next;
        CustomRecipeDatabase active = workspace.activeDatabase();
        activeDatabaseId = active.id();
        pendingDeleteDatabaseId = null;
        selectedRecipeDetail = null;
        selectedSystemRecipeSource = null;
        sourcesPageOpen = false;
        activeIndexDirty = false;
        refreshDatabaseChoiceOptions();
        syncSearchSuggestionSource();
        syncControls();
        restoreSavedScrollOnNextApply = true;
        rebuildActiveIndexNow();
        return true;
    }

    private void setActiveDatabase(String databaseId) {
        if (!browserChromeVisible()) {
            return;
        }
        rememberScrollPosition();
        activeDatabaseId = databaseId == null || databaseId.isBlank() ? workspace.activeDatabaseId() : databaseId;
        workspace = workspace.withActiveDatabase(activeDatabaseId);
        activeDatabaseId = workspace.activeDatabaseId();
        if (repository != null) {
            try {
                repository.saveActiveDatabase(activeDatabaseId);
            } catch (IOException ignored) {}
        }
        pendingDeleteDatabaseId = null;
        selectedRecipeDetail = null;
        selectedSystemRecipeSource = null;
        sourcesPageOpen = false;
        activeIndexDirty = false;
        syncSearchSuggestionSource();
        syncControls();
        restoreSavedScrollOnNextApply = true;
        rebuildActiveIndexNow();
    }

    private void openSourcesPage() {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            rememberScrollPosition();
            selectedRecipeDetail = null;
            selectedSystemRecipeSource = null;
            sourcesPageOpen = false;
            syncSearchSuggestionSource();
            syncControls();
            requestApplyQueryWithSavedScroll();
            return;
        }
        rememberScrollPosition();
        selectedRecipeDetail = null;
        selectedSystemRecipeSource = null;
        sourcesPageOpen = true;
        syncSearchSuggestionSource();
        requestApplyQueryWithSavedScroll();
    }

    private void leaveSourcesPage() {
        if (!browserChromeVisible()) {
            rememberScrollPosition();
            sourcesPageOpen = false;
            selectedSystemRecipeSource = null;
            syncSearchSuggestionSource();
            syncControls();
            requestApplyQueryWithSavedScroll();
            return;
        }
        rememberScrollPosition();
        sourcesPageOpen = false;
        selectedSystemRecipeSource = null;
        syncSearchSuggestionSource();
        requestApplyQueryWithSavedScroll();
    }

    private void openSystemRecipeSource(Namespace source) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            rememberScrollPosition();
            selectedRecipeDetail = null;
            selectedSystemRecipeSource = null;
            sourcesPageOpen = false;
            syncSearchSuggestionSource();
            syncControls();
            requestApplyQueryWithSavedScroll();
            return;
        }
        rememberScrollPosition();
        selectedRecipeDetail = null;
        sourcesPageOpen = true;
        selectedSystemRecipeSource = source;
        ensureSystemCatalogIndex();
        syncSearchSuggestionSource();
        requestApplyQueryWithSavedScroll();
    }

    private void ensureSystemCatalogIndex() {
        if (!databaseScopedIndex || !systemCatalogIndex.records().isEmpty()) {
            return;
        }
        systemCatalogIndex = buildSystemCatalogIndex(systems, systemTags);
    }

    private void leaveSystemRecipeSource() {
        if (!browserChromeVisible()) {
            rememberScrollPosition();
            selectedSystemRecipeSource = null;
            systemRecipeDragSelection = null;
            systemRecipeDragged = false;
            syncSearchSuggestionSource();
            syncControls();
            requestApplyQueryWithSavedScroll();
            return;
        }
        rememberScrollPosition();
        selectedSystemRecipeSource = null;
        systemRecipeDragSelection = null;
        systemRecipeDragged = false;
        syncSearchSuggestionSource();
        if (activeIndexDirty) {
            restoreSavedScrollOnNextApply = true;
            requestRebuildActiveIndex();
        } else {
            requestApplyQueryWithSavedScroll();
        }
    }

    private void openRecipeDetail(RecipeDatabaseRecord record) {
        openRecipeDetail(record, true);
    }

    private void openRecipeDetail(RecipeDatabaseRecord record, boolean clickSound) {
        openRecipeDetail(record, clickSound, RecipeDetailOrigin.databaseList, null);
    }

    private void openRecipeDetail(
        RecipeDatabaseRecord record,
        boolean clickSound,
        RecipeDetailOrigin origin,
        @Nullable Runnable onBack
    ) {
        rememberScrollPosition();
        detailOrigin = origin;
        temporaryDetailBackAction = onBack;
        selectedRecipeDetail = record;
        selectedSystemRecipeSource = null;
        sourcesPageOpen = false;
        selectedProjectionPluginId = null;
        if (!projectionProfileDirty) {
            loadProjectionProfileIntoEditor(
                projectionProfileStore.resolveProfileFor(record.recipe().systemId(), record.recipe().id())
            );
        }
        syncControls();
        syncSearchSuggestionSource();
        if (clickSound) {
            CirrusUiSound.playClickSound();
        }
        notifyExplorerListeners();
        if (origin == RecipeDetailOrigin.plannerProjection) {
            if (lifecycle().unmounted()) {
                refreshOnRemount = true;
            } else {
                restoreSavedScrollOnNextApply = true;
                applyQuery();
            }
        } else {
            requestApplyQueryWithSavedScroll();
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private @Nullable RecipeEntry<?> resolveRecipeKeyEntry(CompiledRecipeKey recipeKey) {
        if (recipeKey.explicitRecipeId().isEmpty()) {
            return null;
        }
        DatabaseRecipeRef ref = new DatabaseRecipeRef(recipeKey.systemId(), recipeKey.explicitRecipeId().get());
        RecipeEntry<?> found = resolveRecipeRef(systems, ref);
        if (found != null) {
            return found;
        }
        try {
            RecipeSystem system = RecipeApi.instance().getSystem(recipeKey.systemId());
            if (system != null) {
                Object raw = system.findRecipe(ref.recipe());
                if (raw == null) {
                    raw = system.findRecipe(ref.recipe().toString());
                }
                if (raw != null && system.basicType().isInstance(raw)) {
                    return RecipeEntry.of(system, raw);
                }
            }
        } catch (RuntimeException ignored) {
            // RecipeApi may be unavailable in isolated headless unit tests.
        }
        return null;
    }

    private static @Nullable RecipeDatabaseRecord findRecipeRecord(
        @Nullable RecipeDatabaseIndex index,
        @Nullable RecipeEntry<?> recipe,
        @Nullable CompiledRecipeKey recipeKey
    ) {
        if (index == null || (recipe == null && recipeKey == null)) {
            return null;
        }
        if (recipe != null) {
            for (RecipeDatabaseRecord record : index.records()) {
                if (recipe.equals(record.recipe())) {
                    return record;
                }
            }
            Namespace targetSys = recipe.systemId();
            ResourceLocation targetId = recipe.id();
            if (targetId != null) {
                for (RecipeDatabaseRecord record : index.records()) {
                    RecipeEntry<?> candidate = record.recipe();
                    if (targetSys.equals(candidate.systemId()) && targetId.equals(candidate.id())) {
                        return record;
                    }
                }
            }
        }
        if (recipeKey != null && recipeKey.explicitRecipeId().isPresent()) {
            Namespace targetSys = recipeKey.systemId();
            ResourceLocation targetId = recipeKey.explicitRecipeId().get();
            for (RecipeDatabaseRecord record : index.records()) {
                RecipeEntry<?> candidate = record.recipe();
                if (targetSys.equals(candidate.systemId()) && targetId.equals(candidate.id())) {
                    return record;
                }
            }
        }
        return null;
    }

    private void leaveRecipeDetail() {
        rememberScrollPosition();
        selectedRecipeDetail = null;
        detailOrigin = RecipeDetailOrigin.databaseList;
        temporaryDetailBackAction = null;
        syncControls();
        notifyExplorerListeners();
        requestApplyQueryWithSavedScroll();
    }

    private void closeRecipeDetail() {
        if (detailOrigin == RecipeDetailOrigin.plannerProjection && temporaryDetailBackAction != null) {
            Runnable back = temporaryDetailBackAction;
            leaveRecipeDetail();
            back.run();
            return;
        }
        if (recipeDetailBackAction != null) {
            rememberScrollPosition();
            recipeDetailBackAction.run();
            return;
        }
        leaveRecipeDetail();
    }

    private void toggleSystemSource(Namespace source) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        CustomRecipeDatabase active = workspace.activeDatabase();
        setSystemSourceEnabled(source, !active.sourceEnabled(source));
    }

    private void setSystemSourceEnabled(Namespace source, boolean enabled) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        rememberScrollPosition();
        CustomRecipeDatabase nextActive = workspace.activeDatabase().withSourceEnabled(source, enabled);
        workspace = workspace.withDatabase(nextActive);
        activeDatabaseId = workspace.activeDatabaseId();
        if (repository != null) {
            try {
                repository.saveWorkspace(workspace);
            } catch (IOException ignored) {}
        }
        syncControls();
        requestDatabaseContentRefreshWithSavedScroll();
    }

    private void setRecipeSelected(DatabaseRecipeRef ref, boolean selected) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        rememberScrollPosition();
        CustomRecipeDatabase nextActive = workspace.activeDatabase().withRecipeSelected(ref, selected);
        workspace = workspace.withDatabase(nextActive);
        activeDatabaseId = workspace.activeDatabaseId();
        if (repository != null) {
            try {
                repository.saveWorkspace(workspace);
            } catch (IOException ignored) {}
        }
        syncControls();
        requestDatabaseContentRefreshWithSavedScroll();
    }

    private void setRecipeSelectionsSelected(List<SystemRecipeSelection> selections, boolean selected) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        rememberScrollPosition();
        CustomRecipeDatabase current = workspace.activeDatabase();
        CustomRecipeDatabase next = current;
        for (SystemRecipeSelection selection : selections) {
            next = next.withRecipeSelected(selection.ref(), selected);
        }
        if (next.equals(current)) {
            return;
        }
        workspace = workspace.withDatabase(next);
        activeDatabaseId = workspace.activeDatabaseId();
        if (repository != null) {
            try {
                repository.saveWorkspace(workspace);
            } catch (IOException ignored) {}
        }
        syncControls();
        requestDatabaseContentRefreshWithSavedScroll();
    }

    private void requestDatabaseContentRefresh() {
        if (selectedSystemRecipeSource != null) {
            activeIndexDirty = true;
            return;
        }
        requestRebuildActiveIndex();
    }

    private void requestDatabaseContentRefreshWithSavedScroll() {
        restoreSavedScrollOnNextApply = true;
        requestDatabaseContentRefresh();
    }

    private void applyRecipeSelection(DatabaseRecipeRef ref, boolean selected, boolean clickSound) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        if (workspace.activeDatabase().contains(ref) == selected) {
            return;
        }
        setRecipeSelected(ref, selected);
        if (clickSound) {
            CirrusUiSound.playClickSound();
        }
    }

    private void requestDeleteActiveDatabase() {
        if (!browserChromeVisible() || workspace.activeDatabase().builtin()) {
            pendingDeleteDatabaseId = null;
            syncControls();
            return;
        }
        if (deleteConfirmPendingForActive()) {
            pendingDeleteDatabaseId = null;
            syncControls();
            return;
        }
        pendingDeleteDatabaseId = activeDatabaseId;
        syncControls();
    }

    private void cancelDeleteActiveDatabase() {
        pendingDeleteDatabaseId = null;
        syncControls();
    }

    private void confirmDeleteActiveDatabase() {
        if (!browserChromeVisible() || !deleteConfirmPendingForActive() || workspace.activeDatabase().builtin()) {
            syncControls();
            return;
        }
        RecipeDatabaseWorkspace next;
        if (repository != null) {
            try {
                next = repository.deleteDatabase(activeDatabaseId);
            } catch (IOException ignored) {
                pendingDeleteDatabaseId = null;
                syncControls();
                return;
            }
        } else {
            next = workspace.withoutDatabase(activeDatabaseId);
        }
        workspace = next;
        activeDatabaseId = workspace.activeDatabaseId();
        pendingDeleteDatabaseId = null;
        selectedRecipeDetail = null;
        selectedSystemRecipeSource = null;
        refreshDatabaseChoiceOptions();
        syncControls();
        restoreSavedScrollOnNextApply = true;
        rebuildActiveIndexNow();
    }

    private boolean deleteConfirmPendingForActive() {
        return pendingDeleteDatabaseId != null && pendingDeleteDatabaseId.equals(activeDatabaseId);
    }

    private boolean activeDatabaseEditable() {
        return browserChromeVisible() && !workspace.activeDatabase().builtin();
    }

    private void refreshDatabaseChoiceOptions() {
        databaseChoice.clearOptions();
        for (CustomRecipeDatabase database : workspace.customDatabases()) {
            databaseChoice.option(database.id(), displayName(database));
        }
        databaseChoice.value(activeDatabaseId);
    }

    private void requestRebuildActiveIndex() {
        if (!lifecycle().mounted()) {
            rebuildActiveIndexNow();
            return;
        }
        if (rebuildActiveIndexScheduled) {
            return;
        }
        rebuildActiveIndexScheduled = true;
        scene().nextTick(() -> {
            rebuildActiveIndexScheduled = false;
            if (lifecycle().mounted()) {
                rebuildActiveIndexNow();
            }
        });
    }

    public void debugToggleSystemSourceGroup(String root) {
        toggleSystemSourceGroup(root);
    }

    private void requestApplyQuery() {
        if (lifecycle().unmounted()) {
            refreshOnRemount = true;
            return;
        }
        if (!lifecycle().mounted()) {
            applyQuery();
            return;
        }
        if (applyQueryScheduled) {
            return;
        }
        scheduleApplyQueryOnScene(scene());
    }

    private void scheduleApplyQueryOnScene(Scene targetScene) {
        if (applyQueryScheduled) {
            return;
        }
        applyQueryScheduled = true;
        long token = ++queryScheduleToken;
        targetScene.nextTick(() -> {
            if (token != queryScheduleToken) {
                return;
            }
            applyQueryScheduled = false;
            if (lifecycle().mounted()) {
                applyQuery();
            } else {
                refreshOnRemount = true;
            }
        });
    }

    private void syncSearchSuggestionSource() {
        if (sourcesPageOpen && selectedSystemRecipeSource == null) {
            searchBox.suggestionSource(new SystemSourceSuggestionSource(systems));
        } else {
            searchBox.suggestionSource(new RecipeDatabaseSuggestionSource(index));
        }
    }

    private void rebuildActiveIndexNow() {
        activeIndexDirty = false;
        if (!databaseScopedIndex) {
            applyQuery();
            return;
        }
        explicitEntries = resolveExplicitEntries(workspace, systems, explicitEntries);
        if (asyncIndexBuildEnabled) {
            startIndexBuild(false);
            return;
        }
        index = buildActiveIndex(workspace, systems, systemTags, explicitEntries, systemCatalogIndex);
        searchBox.suggestionSource(new RecipeDatabaseSuggestionSource(index));
        applyQuery();
    }

    private void startIndexBuild(boolean includeSystemCatalog) {
        if (!asyncIndexBuildEnabled) {
            rebuildActiveIndexNow();
            return;
        }
        long requestId = ++indexBuildRequestId;
        pendingIndexBuild = null;
        RecipeDatabaseWorkspace workspaceSnapshot = workspace;
        List<RecipeSystem<?>> systemSnapshot = List.copyOf(systems);
        Map<Namespace, List<Namespace>> tagSnapshot = Map.copyOf(systemTags);
        Map<String, List<RecipeEntry<?>>> explicitSnapshot = Map.copyOf(explicitEntries);
        DatabaseIndexBuildProgress progress = new DatabaseIndexBuildProgress();
        progress.update(RecipeDatabaseIndex.BuildPhase.queued, 0, 0);
        indexBuildProgress = progress;
        CompletableFuture<IndexBuildResult> future = CirrusUiAsync.databaseIndexTask(() -> {
            progress.update(RecipeDatabaseIndex.BuildPhase.resolvingExplicit, 0, 0);
            Map<String, List<RecipeEntry<?>>> resolvedExplicit = resolveExplicitEntries(
                workspaceSnapshot,
                systemSnapshot,
                explicitSnapshot
            );
            progress.update(RecipeDatabaseIndex.BuildPhase.resolvingExplicit, 1, 1);
            progress.update(
                includeSystemCatalog
                        ? RecipeDatabaseIndex.BuildPhase.buildingCatalog
                        : RecipeDatabaseIndex.BuildPhase.buildingActive,
                0,
                0
            );
            boolean needsCatalog = includeSystemCatalog || systemCatalogIndex.records().isEmpty();
            RecipeDatabaseIndex catalog = needsCatalog
                    ? buildSystemCatalogIndex(systemSnapshot, tagSnapshot, progress)
                    : systemCatalogIndex;
            if (needsCatalog) {
                progress.update(RecipeDatabaseIndex.BuildPhase.buildingActive, 0, 0);
            }
            RecipeDatabaseIndex active = buildActiveIndex(
                workspaceSnapshot,
                systemSnapshot,
                tagSnapshot,
                resolvedExplicit,
                catalog,
                progress
            );
            // Precompute sidebar category trees & trigger trigram/token warmup off the UI thread
            active.warmInteractiveCaches();
            progress.update(RecipeDatabaseIndex.BuildPhase.done, 1, 1);
            return new IndexBuildResult(requestId, needsCatalog, catalog, active, resolvedExplicit);
        });
        pendingIndexBuild = future;
        showIndexProgressStatus();
    }

    private void applyCompletedIndexBuild() {
        CompletableFuture<IndexBuildResult> future = pendingIndexBuild;
        if (future == null) {
            return;
        }
        if (!future.isDone()) {
            updateIndexProgressStatus();
            return;
        }
        pendingIndexBuild = null;
        indexBuildProgress = null;
        IndexBuildResult result;
        try {
            result = future.join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            logger.error(
                "Failed to build recipe database index: database={}, systems={}, explicitDatabases={}",
                workspace.activeDatabaseId(),
                systems.size(),
                explicitEntries.size(),
                cause
            );
            indexProgressStatusText = Component.translatable(
                "cirrus.ui.calculator.database.index_failed",
                cause.getClass().getSimpleName()
            ).getString();
            indexProgressStatusLabel = CirrusText.muted(Component.literal(indexProgressStatusText));
            results.addWidget(indexProgressStatusLabel);
            return;
        }
        if (result.requestId() != indexBuildRequestId) {
            return;
        }
        if (result.includeSystemCatalog()) {
            systemCatalogIndex = result.systemCatalogIndex();
        }
        explicitEntries = result.explicitEntries();
        index = result.activeIndex();
        searchBox.suggestionSource(new RecipeDatabaseSuggestionSource(index));
        RecipeEntry<?> queuedRecipe = pendingOpenRecipe;
        CompiledRecipeKey queuedKey = pendingOpenRecipeKey;
        RecipeDetailOrigin queuedOrigin = pendingOpenRecipeOrigin;
        Runnable queuedBack = pendingOpenRecipeBackAction;
        if (queuedRecipe != null || queuedKey != null) {
            pendingOpenRecipe = null;
            pendingOpenRecipeKey = null;
            pendingOpenRecipeOrigin = RecipeDetailOrigin.databaseList;
            pendingOpenRecipeBackAction = null;
            if (openRecipe(queuedRecipe, queuedKey, queuedOrigin, queuedBack)) {
                return;
            }
        }
        applyQuery();
    }

    private boolean shouldShowIndexProgress() {
        return browserChromeVisible()
                && selectedRecipeDetail == null
                && selectedSystemRecipeSource == null
                && !sourcesPageOpen
                && pendingIndexBuild != null;
    }

    private void showIndexProgressStatus() {
        if (!shouldShowIndexProgress()) {
            return;
        }
        String text = currentIndexProgressText();
        indexProgressStatusText = text;
        indexProgressStatusLabel = CirrusText.muted(Component.literal(text));
        results.addWidget(indexProgressStatusLabel);
    }

    private void updateIndexProgressStatus() {
        if (!shouldShowIndexProgress()) {
            indexProgressStatusLabel = null;
            indexProgressStatusText = "";
            return;
        }
        if (indexProgressStatusLabel == null) {
            if (results.children().isEmpty()) {
                showIndexProgressStatus();
            }
            return;
        }
        String text = currentIndexProgressText();
        if (!text.equals(indexProgressStatusText)) {
            indexProgressStatusText = text;
            indexProgressStatusLabel.setText(Component.literal(text));
        }
    }

    private String currentIndexProgressText() {
        DatabaseIndexBuildProgress progress = indexBuildProgress;
        if (progress == null) {
            return CirrusLangs.Calculator.Database.indexing.component().getString();
        }
        return progress.text();
    }

    private void refreshSortTooltipIfHovered() {
        if (!sortButton.hovered()) {
            return;
        }
        sortButton.scene().setHoverTooltip(sortTooltip());
    }

    private void refreshSortDirectionTooltipIfHovered() {
        if (!sortDirectionButton.hovered()) {
            return;
        }
        sortDirectionButton.scene().setHoverTooltip(sortDirectionTooltip());
    }

    private void refreshViewTooltipIfHovered() {
        if (!viewButton.hovered()) {
            return;
        }
        viewButton.scene().setHoverTooltip(viewTooltip());
    }

    private void refreshCreateDatabaseTooltipIfHovered() {
        if (!createDatabaseButton.hovered()) {
            return;
        }
        createDatabaseButton.scene().setHoverTooltip(createDatabaseTooltip());
    }

    private void toggleSystemSourceGroup(String root) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        List<Namespace> sources = groupedSourcesByRoot().get(root);
        if (sources == null || sources.isEmpty()) {
            return;
        }
        boolean allEnabled = true;
        CustomRecipeDatabase active = workspace.activeDatabase();
        for (Namespace source : sources) {
            if (!active.sourceEnabled(source)) {
                allEnabled = false;
                break;
            }
        }
        setSystemSourcesEnabled(sources, !allEnabled);
    }

    private void setSystemSourcesEnabled(List<Namespace> sources, boolean enabled) {
        if (!browserChromeVisible() || !activeDatabaseEditable()) {
            syncControls();
            return;
        }
        rememberScrollPosition();
        CustomRecipeDatabase nextActive = workspace.activeDatabase();
        for (Namespace source : sources) {
            nextActive = nextActive.withSourceEnabled(source, enabled);
        }
        workspace = workspace.withDatabase(nextActive);
        activeDatabaseId = workspace.activeDatabaseId();
        if (repository != null) {
            try {
                repository.saveWorkspace(workspace);
            } catch (IOException ignored) {}
        }
        syncControls();
        requestDatabaseContentRefreshWithSavedScroll();
    }

    private Tooltip viewTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(() -> ExecutionOverlayUi.tooltipTitle(viewMode.labelEntry()));
        tooltip.add(() -> ExecutionOverlayUi.tooltipBody(viewMode.descriptionEntry()));
        tooltip.add(
            () -> ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi
                        .tr(CirrusLangs.Calculator.Database.next, ExecutionOverlayUi.tr(nextViewMode().labelEntry()))
            )
        );
        return tooltip;
    }

    private ViewMode nextViewMode() {
        return viewMode == ViewMode.grid ? ViewMode.list : ViewMode.grid;
    }

    private Tooltip searchTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.search));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.searchDesc));
        return tooltip;
    }

    private Tooltip databaseChoiceTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.select));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.selectDesc));
        if (!activeDatabaseEditable()) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.readOnlyBuiltinDesc));
        }
        tooltip.add(
            ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi
                        .tr(CirrusLangs.Calculator.Database.active, displayName(workspace.activeDatabase()).getString())
            )
        );
        return tooltip;
    }

    private Tooltip createDatabaseTooltip() {
        Tooltip tooltip = Tooltip.create();
        if (createDatabaseEditorOpen) {
            tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.createCancel));
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.createCancelDesc));
        } else {
            tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.create));
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.createDesc));
        }
        return tooltip;
    }

    private Tooltip createDatabaseNameTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.createNamePlaceholder));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.createNameDesc));
        return tooltip;
    }

    private Tooltip confirmCreateDatabaseTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.createConfirm));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.createConfirmDesc));
        return tooltip;
    }

    private Tooltip deleteDatabaseTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.delete));
        if (workspace.activeDatabase().builtin()) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.deleteBuiltinDesc));
        } else if (deleteConfirmPendingForActive()) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.deleteConfirmDesc));
        } else {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.deleteDesc));
        }
        return tooltip;
    }

    private Tooltip sourcesTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.sources));
        tooltip.add(
            ExecutionOverlayUi.tooltipBody(
                activeDatabaseEditable()
                        ? CirrusLangs.Calculator.Database.sourcesDesc
                        : CirrusLangs.Calculator.Database.sourcesBuiltinDesc
            )
        );
        tooltip.add(
            ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi
                        .tr(CirrusLangs.Calculator.Database.active, displayName(workspace.activeDatabase()).getString())
            )
        );
        return tooltip;
    }

    private Tooltip sortTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.sort));
        tooltip.add(
            () -> ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.current, sortMode.label().getString())
            )
        );
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sortDesc));
        tooltip.add(
            () -> ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.next, nextSortMode().label().getString())
            )
        );
        return tooltip;
    }

    private Tooltip sortDirectionTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(() -> ExecutionOverlayUi.tooltipTitle(sortDirection.labelEntry()));
        tooltip.add(
            () -> ExecutionOverlayUi.tooltipAccentText(
                ExecutionOverlayUi
                        .tr(CirrusLangs.Calculator.Database.current, ExecutionOverlayUi.tr(sortDirection.labelEntry()))
            )
        );
        return tooltip;
    }

    private Tooltip plannerBackTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Workbench.Mode.planner));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Workbench.Copilot.projectionConfigureDesc));
        return tooltip;
    }

    private Tooltip allResultsTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitle(CirrusLangs.Calculator.Database.allResults));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.allResultsDesc));
        return tooltip;
    }

    private Tooltip sourceRecipePageTooltip(Namespace source) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitleText(sourceButtonLabel(source)));
        tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourceRecipesDesc));
        tooltip.add(ExecutionOverlayUi.tooltipAccentText(source.toString()));
        return tooltip;
    }

    private Tooltip systemRecipeBulkTooltip(boolean selected) {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(
            ExecutionOverlayUi.tooltipTitle(
                selected ? CirrusLangs.Calculator.Database.bulkSelect : CirrusLangs.Calculator.Database.bulkClear
            )
        );
        tooltip.add(
            ExecutionOverlayUi.tooltipBody(
                selected
                        ? CirrusLangs.Calculator.Database.bulkSelectDesc
                        : CirrusLangs.Calculator.Database.bulkClearDesc
            )
        );
        return tooltip;
    }

    private SortMode nextSortMode() {
        return switch (sortMode) {
            case relevance -> SortMode.name;
            case name -> SortMode.database;
            case database -> SortMode.system;
            case system -> SortMode.relevance;
        };
    }

    private static RecipeContent preview(@Nullable RecipeProjection projection) {
        return outputPreviews(projection).stream().findFirst().orElseGet(RecipeContent::empty);
    }

    private static List<RecipeContent> inputPreviews(
        @Nullable RecipeProjection projection,
        @Nullable ProjectedRecipe projected
    ) {
        if (projected == null) {
            return inputPreviews(projection);
        }
        ArrayList<RecipeContent> inputs = new ArrayList<>();
        for (InputContent input : projected.inputs()) {
            if (isVisibleRecipePreviewContent(input)) {
                inputs.add(input);
            }
        }
        return List.copyOf(inputs);
    }

    private static List<RecipeContent> inputPreviews(@Nullable RecipeProjection projection) {
        if (projection == null) {
            return List.of();
        }
        ArrayList<RecipeContent> inputs = new ArrayList<>();
        for (ProjectionSlot<InputContent> input : projection.inputs()) {
            if (isVisibleRecipePreviewContent(input.content())) {
                inputs.add(input.content());
            }
        }
        return List.copyOf(inputs);
    }

    private static List<RecipeContent> outputPreviews(
        @Nullable RecipeProjection projection,
        @Nullable ProjectedRecipe projected
    ) {
        if (projected == null) {
            return outputPreviews(projection);
        }
        ArrayList<RecipeContent> outputs = new ArrayList<>();
        for (OutputContent output : projected.outputs()) {
            if (isVisibleRecipePreviewContent(output)) {
                outputs.add(output);
            }
        }
        return List.copyOf(outputs);
    }

    private static List<RecipeContent> outputPreviews(@Nullable RecipeProjection projection) {
        if (projection == null) {
            return List.of();
        }
        ArrayList<RecipeContent> outputs = new ArrayList<>();
        for (ProjectionSlot<OutputContent> output : projection.outputs()) {
            if (isVisibleRecipePreviewContent(output.content())) {
                outputs.add(output.content());
            }
        }
        return List.copyOf(outputs);
    }

    private static boolean isVisibleRecipePreviewContent(@Nullable RecipeContent content) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        return !(content instanceof ValueContent<?> value
                && (value.type() == CirrusTypes.Contents.energy || value.type() == CirrusTypes.Contents.time));
    }

    private static String formatCompactEnergy(long fe) {
        return NumberUtils.toSuffix(fe) + " FE";
    }

    private static String formatCompactTicks(long ticks) {
        if (ticks >= 20L) {
            double sec = ticks / 20.0;
            return Math.abs(sec - Math.rint(sec)) < 0.05
                    ? Math.round(sec) + "s"
                    : String.format(Locale.ROOT, "%.1fs", sec);
        }
        return ticks + "t";
    }

    private @Nullable ProjectionResult projectionResult(@Nullable RecipeProjection projection) {
        if (projection == null) {
            return null;
        }
        return projectionResult(projection, projectionContext());
    }

    private @Nullable ProjectionResult projectionResult(RecipeProjection projection, ExecutionContext context) {
        try {
            return ProjectionPipeline.fromRegistry().trace(context, projection);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private ExecutionContext projectionContext() {
        return projectionContext(Map.of());
    }

    private ExecutionContext projectionContext(Map<Namespace, Object> overrides) {
        ExecutionContext databaseContext = ProjectionContexts
                .database(globalProjectionContext, activeDatabaseProjectionContext());
        for (ProjectionPlugin plugin : projectionPlugins) {
            Object override = overrides.get(plugin.id());
            databaseContext.set(
                plugin.enabledKey(),
                override instanceof Boolean enabled ? enabled : projectionPluginEnabled(plugin)
            );
        }
        for (ProjectionContextOption<?> option : projectionContextOptions) {
            applyProjectionContextValue(
                databaseContext,
                option,
                overrides.getOrDefault(option.id(), projectionContextValues.get(option.id()))
            );
        }
        databaseContext.set(ProjectionKeys.ruleOverrides, projectionProfileStore.overrideSnapshot());
        if (calculatorProjectionContext != null) {
            return ProjectionContexts.calculator(databaseContext, calculatorProjectionContext);
        }
        return databaseContext;
    }

    private DatabaseProjectionContext activeDatabaseProjectionContext() {
        CustomRecipeDatabase active = workspace.activeDatabase();
        return new DatabaseProjectionContext(active.id(), displayName(active).getString(), active.builtin());
    }

    private <T> void applyProjectionContextValue(ExecutionContext context, ProjectionContextOption<T> option) {
        applyProjectionContextValue(context, option, projectionContextValues.get(option.id()));
    }

    private <T> void applyProjectionContextValue(
        ExecutionContext context,
        ProjectionContextOption<T> option,
        @Nullable Object value
    ) {
        context.set(option.key(), option.normalize(value));
    }

    private static SizedTexture changeRowActionIcon(ProjectionDisplayModel.ChangeRow row) {
        return switch (row.status()) {
            case added -> CirrusTextures.Icon.Small.plus;
            case removed -> CirrusTextures.Icon.Small.minus;
            default -> CirrusTextures.Icon.arrowRight;
        };
    }

    private static ToIntFunction<CirrusPalette> changeRowColor(ProjectionDisplayModel.ChangeRow row) {
        return switch (row.status()) {
            case added -> CirrusPalette::diffAdded;
            case removed -> CirrusPalette::diffRemoved;
            case transformed -> CirrusPalette::costH;
            case moved -> CirrusPalette::costP;
            case adjusted -> CirrusPalette::focusRing;
            case unchanged -> CirrusPalette::textMuted;
        };
    }

    private static String changeRowLabel(ProjectionDisplayModel.ChangeRow row) {
        String channelLabel = ExecutionOverlayUi.tr(
            row.channel() == SlotChannel.input
                    ? CirrusLangs.Calculator.Database.Effect.input
                    : CirrusLangs.Calculator.Database.Effect.output
        );
        SlotAddress addr = row.address();
        String addrLabel = addr == null ? "" : addr.shortLabel();
        if (addr instanceof SlotAddress.GridCell) {
            return channelLabel + " " + addrLabel + " · " + row.status().name();
        }
        return switch (row.status()) {
            case added -> channelLabel + " " + addrLabel + " +";
            case removed -> channelLabel + " " + addrLabel + " \u00d7";
            case moved -> channelLabel + " " + addrLabel + " \u2192";
            case transformed -> channelLabel + " " + addrLabel + " \u21c4";
            default -> channelLabel + " " + addrLabel;
        };
    }

    private static String changeRowSummary(ProjectionDisplayModel.ChangeRow row) {
        long beforeAmount = amountOf(row.before());
        long afterAmount = amountOf(row.after());
        if (row.before() == null && row.after() != null) {
            return "+" + afterAmount;
        }
        if (row.before() != null && row.after() == null) {
            return "-" + beforeAmount;
        }
        if (row.status() == SlotDiff.DiffStatus.transformed) {
            return row.badge().isEmpty() ? "\u21c4" : row.badge();
        }
        String value = beforeAmount + " -> " + afterAmount;
        Double factor = amountFactor(beforeAmount, afterAmount);
        if (factor != null && Math.abs(factor - 1.0D) > 0.00001D) {
            value += " x" + trimDouble(factor);
        }
        return value;
    }

    private static @Nullable Double amountFactor(long before, long after) {
        return before <= 0L ? null : (double) after / (double) before;
    }

    private static String trimDouble(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.00001D) {
            return Long.toString(Math.round(value));
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String formatEffectIds(Iterable<Namespace> ids) {
        StringBuilder sb = new StringBuilder();
        for (Namespace id : ids) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(id);
        }
        return sb.toString();
    }

    private static String formatShortEffectIds(Iterable<Namespace> ids) {
        StringBuilder sb = new StringBuilder();
        for (Namespace id : ids) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append("calculator_cirrus".equals(id.root()) ? id.path() : id.toString());
        }
        return sb.toString();
    }

    private Tooltip projectionEffectMergeTooltip() {
        Tooltip tooltip = Tooltip.create();
        tooltip.add(CirrusLangs.Calculator.Database.effectsMerge.component(), Tooltip.title);
        tooltip.add(CirrusLangs.Calculator.Database.effectsMergeDesc.component());
        tooltip.add(
            CirrusLangs.Calculator.Settings.switchState.component(
                (projectionEffectsMerged
                        ? CirrusLangs.Calculator.Settings.switchOn
                        : CirrusLangs.Calculator.Settings.switchOff).string()
            )
        );
        return tooltip;
    }

    private OreUiRichTooltip changeRowRichTooltip(ProjectionDisplayModel.ChangeRow row) {
        String title = row.isMeta()
                ? (row.metaSummary() == null ? "Metadata" : row.metaSummary())
                : changeRowLabel(row);
        OreUiRichTooltip.Tone tone = switch (row.status()) {
            case added -> OreUiRichTooltip.Tone.positive;
            case removed -> OreUiRichTooltip.Tone.danger;
            case transformed -> OreUiRichTooltip.Tone.warning;
            case moved -> OreUiRichTooltip.Tone.costP;
            case adjusted -> OreUiRichTooltip.Tone.accent;
            case unchanged -> OreUiRichTooltip.Tone.secondary;
        };
        String badge = row.status().name().toUpperCase()
                + (row.badge().isEmpty() ? "" : " " + row.badge());
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(Component.literal(title))
                .badge(badge, tone);
        if (!row.effectIds().isEmpty()) {
            builder.keyValue(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectSource),
                formatEffectIds(row.effectIds()),
                OreUiRichTooltip.Tone.muted
            );
        }
        if (row.mergedStepCount() > 1) {
            builder.keyValue(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effects),
                Integer.toString(row.mergedStepCount()),
                OreUiRichTooltip.Tone.accent
            );
        }
        if (!row.isMeta()) {
            builder.keyValue(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectBefore),
                row.before() == null ? "(empty)" : describeContent(row.before()),
                OreUiRichTooltip.Tone.secondary
            );
            builder.keyValue(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectAfter),
                row.after() == null ? "(removed)" : describeContent(row.after()),
                tone
            );
            if (row.status() == SlotDiff.DiffStatus.adjusted) {
                long beforeAmt = amountOf(row.before());
                long afterAmt = amountOf(row.after());
                builder.keyValue(
                    ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectDelta),
                    Long.toString(afterAmt - beforeAmt),
                    tone
                );
                Double factor = amountFactor(beforeAmt, afterAmt);
                if (factor != null) {
                    builder.keyValue(
                        ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectFactor),
                        trimDouble(factor) + "x",
                        OreUiRichTooltip.Tone.accent
                    );
                }
            }
            if (row.movedFrom() != null) {
                builder.keyValue("Moved From", row.movedFrom().shortLabel(), OreUiRichTooltip.Tone.costP);
            }
        }
        return builder.build();
    }

    private static String describeContent(RecipeContent content) {
        return ProjectionDiffTemplates.describeContent(content);
    }

    private Tooltip changeRowTooltip(ProjectionDisplayModel.ChangeRow row) {
        Tooltip tooltip = Tooltip.create();
        String title = row.isMeta()
                ? (row.metaSummary() == null ? "Metadata" : row.metaSummary())
                : changeRowLabel(row);
        tooltip.add(ExecutionOverlayUi.tooltipTitleText(title));
        RichTooltipComponent.Builder builder = RichTooltipComponent.builder();
        if (!row.effectIds().isEmpty()) {
            builder.kv(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectSource),
                ExecutionOverlayUi.tooltipTextSecondary,
                formatEffectIds(row.effectIds()),
                ExecutionOverlayUi.tooltipTextPrimary
            );
        }
        if (row.mergedStepCount() > 1) {
            builder.kv(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effects),
                ExecutionOverlayUi.tooltipTextSecondary,
                Integer.toString(row.mergedStepCount()),
                ExecutionOverlayUi.tooltipAccent
            );
        }
        if (!row.isMeta()) {
            builder.kv(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectBefore),
                ExecutionOverlayUi.tooltipTextSecondary,
                row.before() == null ? "(empty)" : describeContent(row.before()),
                ExecutionOverlayUi.tooltipTextPrimary
            );
            builder.kv(
                ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectAfter),
                ExecutionOverlayUi.tooltipTextSecondary,
                row.after() == null ? "(removed)" : describeContent(row.after()),
                ExecutionOverlayUi.tooltipTextPrimary
            );
            if (row.status() == SlotDiff.DiffStatus.adjusted) {
                long beforeAmt = amountOf(row.before());
                long afterAmt = amountOf(row.after());
                builder.kv(
                    ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectDelta),
                    ExecutionOverlayUi.tooltipTextSecondary,
                    Long.toString(afterAmt - beforeAmt),
                    changeRowColor(row).applyAsInt(CirrusUiTheme.palette(this))
                );
                Double factor = amountFactor(beforeAmt, afterAmt);
                if (factor != null) {
                    builder.kv(
                        ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.effectFactor),
                        ExecutionOverlayUi.tooltipTextSecondary,
                        trimDouble(factor),
                        ExecutionOverlayUi.tooltipAccent
                    );
                }
            }
            if (row.movedFrom() != null) {
                builder.kv(
                    "Moved From",
                    ExecutionOverlayUi.tooltipTextSecondary,
                    row.movedFrom().shortLabel(),
                    ExecutionOverlayUi.tooltipAccent
                );
            }
        }
        tooltip.add(builder.build());
        return tooltip;
    }

    private static long amountOf(@Nullable RecipeContent content) {
        return content == null ? 0L : content.amount();
    }

    private static String recipeLabel(RecipeDatabaseRecord record) {
        return record.recipe().id() == null ? record.recipe().toString() : record.recipe().id().toString();
    }

    private static String systemLabel(RecipeDatabaseRecord record) {
        return record.recipe().systemId().toString();
    }

    private static String systemGroupKey(RecipeDatabaseRecord record) {
        List<Namespace> tags = record.systemTags();
        return tags.isEmpty() ? systemLabel(record) : tags.getFirst().toString();
    }

    private static String shortRecipeLabel(RecipeDatabaseRecord record) {
        String label = recipeLabel(record);
        int slash = label.indexOf(':');
        return slash >= 0 && slash + 1 < label.length() ? label.substring(slash + 1) : label;
    }

    private static String shortNamespace(Namespace id) {
        String path = id.path();
        int slash = path.lastIndexOf('/');
        return slash >= 0 && slash + 1 < path.length() ? id.root() + ":" + path.substring(slash + 1) : id.toString();
    }

    private static Component displayName(CustomRecipeDatabase database) {
        return database.builtin()
                ? CirrusLangs.Calculator.Database.builtin.component()
                : Component.literal(database.name());
    }

    private Tooltip sourceTooltip(Namespace source) {
        CustomRecipeDatabase active = workspace.activeDatabase();
        Tooltip tooltip = Tooltip.create();
        tooltip.add(ExecutionOverlayUi.tooltipTitleText(source.toString()));
        if (!active.hasSource(source)) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourceAvailable));
        } else if (active.sourceDisabled(source)) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourceDisabled));
        } else if (active.sourceEnabled(source)) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourceEnabled));
        } else {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.sourceAvailable));
        }
        return tooltip;
    }

    private static String humanizeTag(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return CoPilotPaint.humanizeId(raw);
    }

    private static List<OreUiRichTooltip.ItemBadge> toItemBadges(List<RecipeContent> contents) {
        if (contents == null || contents.isEmpty()) {
            return List.of();
        }
        List<OreUiRichTooltip.ItemBadge> badges = new ArrayList<>(contents.size());
        for (RecipeContent content : contents) {
            var stack = RecipeContentSlotWidget.previewStack(content);
            if (stack == null) {
                continue;
            }
            String formatted = OreUiSlotAmount.format(content.amount());
            badges.add(OreUiRichTooltip.ItemBadge.of(stack, formatted.isEmpty() ? null : Component.literal(formatted)));
        }
        return badges;
    }

    private OreUiRichTooltip buildSystemRecipeRichTooltip(RecipeDatabaseRecord record, DatabaseRecipeRef ref) {
        CustomRecipeDatabase active = workspace.activeDatabase();
        String statusBadge;
        OreUiRichTooltip.Tone badgeTone;
        if (active.contains(ref)) {
            statusBadge = "INCLUDED";
            badgeTone = OreUiRichTooltip.Tone.positive;
        } else if (active.sourceEnabled(ref.system())) {
            statusBadge = "BY SOURCE";
            badgeTone = OreUiRichTooltip.Tone.accent;
        } else {
            statusBadge = "AVAILABLE";
            badgeTone = OreUiRichTooltip.Tone.muted;
        }
        List<RecipeContent> ins = ExecutionOverlayContentHelper
                .mergeStackedContents(inputPreviews(record.projection()));
        List<RecipeContent> outs = ExecutionOverlayContentHelper
                .mergeStackedContents(outputPreviews(record.projection()));
        RecipeContent lead = outs.isEmpty() ? preview(record.projection()) : outs.get(0);
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(shortRecipeLabel(record))
                .subtitle(recipeLabel(record)).icon(RecipeContentSlotWidget.previewStack(lead))
                .badge(statusBadge, badgeTone);
        List<OreUiRichTooltip.ItemBadge> inBadges = toItemBadges(ins);
        List<OreUiRichTooltip.ItemBadge> outBadges = toItemBadges(outs);
        if (!inBadges.isEmpty() || !outBadges.isEmpty()) {
            builder.itemFlow(Component.translatable("cirrus.ui.workbench.common.formula"), inBadges, outBadges);
        }
        return builder.keyValue(Component.translatable("cirrus.ui.workbench.database.system_label"), Component.literal(systemLabel(record)), OreUiRichTooltip.Tone.secondary)
                .footer(Component.translatable("cirrus.ui.calculator.database.footer_toggle_recipe")).build();
    }

    private Tooltip systemRecipeSelectionTooltip(RecipeDatabaseRecord record, DatabaseRecipeRef ref) {
        Tooltip tooltip = recipeTooltip(record);
        CustomRecipeDatabase active = workspace.activeDatabase();
        if (active.contains(ref)) {
            tooltip.add(
                ExecutionOverlayUi
                        .tooltipAccentText(ExecutionOverlayUi.tr(CirrusLangs.Calculator.Database.recipeSelected))
            );
        } else if (active.sourceEnabled(ref.system())) {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.recipeIncludedBySource));
        } else {
            tooltip.add(ExecutionOverlayUi.tooltipBody(CirrusLangs.Calculator.Database.recipeAvailable));
        }
        return tooltip;
    }

    private Component systemRecipeSelectionStatus(DatabaseRecipeRef ref) {
        CustomRecipeDatabase active = workspace.activeDatabase();
        if (active.contains(ref)) {
            return CirrusLangs.Calculator.Database.recipeStatusSelected.component();
        }
        if (active.sourceEnabled(ref.system())) {
            return CirrusLangs.Calculator.Database.recipeStatusIncludedBySource.component();
        }
        return CirrusLangs.Calculator.Database.recipeStatusAvailable.component();
    }

    private int systemRecipeSelectionStatusColor(DatabaseRecipeRef ref, CirrusPalette palette) {
        return palette.focusRing();
    }

    private static String sourceButtonLabel(Namespace source) {
        return source.toString();
    }

    private static @Nullable Namespace parseNamespace(String sourceId) {
        if (sourceId == null || sourceId.isBlank()) {
            return null;
        }
        return Namespace.maybe(sourceId.strip());
    }

    private static @Nullable DatabaseRecipeRef parseRecipeRef(String sourceId, String recipeId) {
        Namespace source = parseNamespace(sourceId);
        if (source == null || recipeId == null || recipeId.isBlank()) {
            return null;
        }
        ResourceLocation recipe = ResourceLocation.tryParse(recipeId.strip());
        return recipe == null ? null : new DatabaseRecipeRef(source, recipe);
    }

    private static final class SystemRecipeSelection {
        private final RecipeDatabaseRecord record;
        private final DatabaseRecipeRef ref;
        private final String label;
        private @Nullable List<RecipeContent> outputPreviews;
        private int fittedLabelWidth = Integer.MIN_VALUE;
        private String fittedLabel = "";

        private SystemRecipeSelection(RecipeDatabaseRecord record, DatabaseRecipeRef ref) {
            this.record = record;
            this.ref = ref;
            this.label = recipeLabel(record);
        }

        private RecipeDatabaseRecord record() {
            return record;
        }

        private DatabaseRecipeRef ref() {
            return ref;
        }

        private List<RecipeContent> outputPreviews() {
            List<RecipeContent> current = outputPreviews;
            if (current == null) {
                current = DatabasePage.outputPreviews(record.projection());
                outputPreviews = current;
            }
            return current;
        }

        private String fittedLabel(Font font, int width) {
            if (fittedLabelWidth != width) {
                fittedLabelWidth = width;
                fittedLabel = fitText(font, label, width);
            }
            return fittedLabel;
        }
    }

    private static RecipeDatabaseIndex buildActiveIndex(
        RecipeDatabaseWorkspace workspace,
        List<RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        RecipeDatabaseIndex systemCatalogIndex
    ) {
        return buildActiveIndex(
            workspace,
            systems,
            systemTags,
            explicitEntries,
            systemCatalogIndex,
            RecipeDatabaseIndex.BuildProgress.none()
        );
    }

    private static RecipeDatabaseIndex buildActiveIndex(
        RecipeDatabaseWorkspace workspace,
        List<RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        RecipeDatabaseIndex systemCatalogIndex,
        RecipeDatabaseIndex.BuildProgress progress
    ) {
        CustomRecipeDatabase active = workspace.activeDatabase();
        if (active.builtin()) {
            return systemCatalogIndex;
        }
        progress.update(RecipeDatabaseIndex.BuildPhase.buildingActive, 0, 1);
        RecipeDatabaseIndex derived = RecipeDatabaseIndex
                .derive(systemCatalogIndex, active.definition(0), active.enabledSources(), active.recipes());
        progress.update(RecipeDatabaseIndex.BuildPhase.buildingActive, 1, 1);
        return derived;
    }

    /**
     * Builds the system-catalog index in the background so the first page open
     * does not pay the full resolve cost. A later page open reuses the cached
     * catalog via {@link RecipeDatabaseCatalogCache}.
     */
    public static void prewarmSystemCatalogIndex(String reason) {
        try {
            RecipeApi api = RecipeApi.instance();
            List<RecipeSystem<?>> systems = new ArrayList<>();
            Map<Namespace, List<Namespace>> systemTags = new HashMap<>();
            for (RecipeSystem<?> system : api.allSystems()) {
                systems.add(system);
                ArrayList<Namespace> tags = new ArrayList<>();
                api.getSystemTags(system.systemId()).forEach(tags::add);
                if (!tags.isEmpty()) {
                    systemTags.put(system.systemId(), List.copyOf(tags));
                }
            }
            CirrusUiAsync.databaseIndexTask(() -> {
                long startNanos = System.nanoTime();
                RecipeDatabaseIndex index = RecipeDatabaseCatalogCache.getOrBuild(
                    systems,
                    systemTags,
                    RecipeDatabaseIndex.BuildProgress.none(),
                    RecipeDatabaseFailureRegistry.shared()
                );
                index.warmInteractiveCaches();
                logger.info(
                    "database.index.prewarm.finish reason={} elapsedMs={} records={}",
                    reason,
                    (System.nanoTime() - startNanos) / 1_000_000L,
                    index.records().size()
                );
                return null;
            });
        } catch (RuntimeException exception) {
            logger.warn("database.index.prewarm.failed reason={} cause={}", reason, exception.toString());
        }
    }

    private static RecipeDatabaseIndex buildSystemCatalogIndex(
        List<RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags
    ) {
        return buildSystemCatalogIndex(systems, systemTags, RecipeDatabaseIndex.BuildProgress.none());
    }

    private static RecipeDatabaseIndex buildSystemCatalogIndex(
        List<RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        RecipeDatabaseIndex.BuildProgress progress
    ) {
        return RecipeDatabaseCatalogCache
                .getOrBuild(systems, systemTags, progress, RecipeDatabaseFailureRegistry.shared());
    }

    private static RecipeDatabaseIndex calculatorProjectionIndex(RecipeEntry<?> recipe) {
        if (recipe == null) {
            return RecipeDatabaseIndex.ofRecords(List.of());
        }
        DatabaseDefinition database = new DatabaseDefinition(
            "calculator_projection",
            "Calculator Projection",
            DatabaseKind.custom,
            true,
            0,
            List.of()
        );
        return RecipeDatabaseIndex.build(
            List.of(database),
            Lists.immutable.of(recipe.system()),
            calculatorProjectionSystemTags(recipe),
            Map.of(database.id(), List.of(recipe)),
            RecipeDatabaseIndex.BuildProgress.none(),
            null
        );
    }

    private static Map<Namespace, List<Namespace>> calculatorProjectionSystemTags(RecipeEntry<?> recipe) {
        try {
            ArrayList<Namespace> tags = new ArrayList<>();
            RecipeApi.instance().getSystemTags(recipe.systemId()).forEach(tags::add);
            return tags.isEmpty() ? Map.of() : Map.of(recipe.systemId(), List.copyOf(tags));
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static Map<String, List<RecipeEntry<?>>> resolveExplicitEntries(
        RecipeDatabaseWorkspace workspace,
        List<RecipeSystem<?>> systems,
        Map<String, List<RecipeEntry<?>>> fallbackEntries
    ) {
        LinkedHashMap<String, List<RecipeEntry<?>>> out = new LinkedHashMap<>();
        for (CustomRecipeDatabase database : workspace.customDatabases()) {
            ArrayList<RecipeEntry<?>> entries = new ArrayList<>();
            for (DatabaseRecipeRef ref : database.recipes()) {
                if (!database.recipeEnabled(ref)) {
                    continue;
                }
                RecipeEntry<?> entry = resolveRecipeRef(systems, ref);
                if (entry == null) {
                    entry = fallbackRecipeEntry(fallbackEntries, database.definitionId(), ref);
                }
                if (entry != null) {
                    entries.add(entry);
                }
            }
            if (!entries.isEmpty()) {
                out.put(database.definitionId(), List.copyOf(entries));
            }
        }
        return Map.copyOf(out);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static @Nullable RecipeEntry<?> resolveRecipeRef(List<RecipeSystem<?>> systems, DatabaseRecipeRef ref) {
        for (RecipeSystem system : systems) {
            if (!system.systemId().equals(ref.system())) {
                continue;
            }
            Object recipe = system.findRecipe(ref.recipe());
            if (recipe == null) {
                recipe = system.findRecipe(ref.recipe().toString());
            }
            if (recipe != null && system.basicType().isInstance(recipe)) {
                return RecipeEntry.of(system, recipe);
            }
        }
        return null;
    }

    private static @Nullable RecipeEntry<?> fallbackRecipeEntry(
        Map<String, List<RecipeEntry<?>>> fallbackEntries,
        String definitionId,
        DatabaseRecipeRef ref
    ) {
        for (RecipeEntry<?> entry : fallbackEntries.getOrDefault(definitionId, List.of())) {
            DatabaseRecipeRef entryRef = DatabaseRecipeRef.fromEntry(entry);
            if (ref.equals(entryRef)) {
                return entry;
            }
        }
        return null;
    }

    private static DatabaseContext fixedContext(RecipeDatabaseIndex index) {
        return new DatabaseContext(
            Checks.checkNotNull(index, "index"),
            RecipeDatabaseWorkspace.defaults(),
            null,
            List.of(),
            Map.of(),
            Map.of(),
            List.of(),
            List.of(),
            ProjectionContexts.global(),
            null,
            null,
            DatabasePageChrome.databaseBrowser,
            false,
            false
        );
    }

    private static DatabaseContext calculatorProjectionLocalContext(RecipeDatabaseIndex index) {
        return new DatabaseContext(
            Checks.checkNotNull(index, "index"),
            RecipeDatabaseWorkspace.defaults(),
            null,
            List.of(),
            Map.of(),
            Map.of(),
            projectionPluginsFromApi(),
            projectionContextOptionsFromApi(),
            ProjectionContexts.global(),
            null,
            null,
            DatabasePageChrome.databaseBrowser,
            false,
            false
        );
    }

    private static DatabaseContext workspaceContext(
        RecipeDatabaseWorkspace workspace,
        List<? extends RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        @Nullable FileRecipeDatabaseRepository repository
    ) {
        return new DatabaseContext(
            RecipeDatabaseIndex.ofRecords(List.of()),
            Checks.checkNotNull(workspace, "workspace"),
            repository,
            copySystems(systems),
            copySystemTags(systemTags),
            copyExplicitEntries(explicitEntries),
            projectionPluginsFromApi(),
            projectionContextOptionsFromApi(),
            ProjectionContexts.global(),
            null,
            null,
            DatabasePageChrome.databaseBrowser,
            true,
            false
        );
    }

    private static List<RecipeSystem<?>> copySystems(List<? extends RecipeSystem<?>> systems) {
        if (systems == null || systems.isEmpty()) {
            return List.of();
        }
        ArrayList<RecipeSystem<?>> out = new ArrayList<>();
        for (RecipeSystem<?> system : systems) {
            if (system != null) {
                out.add(system);
            }
        }
        return List.copyOf(out);
    }

    private static Map<Namespace, List<Namespace>> copySystemTags(Map<Namespace, List<Namespace>> tags) {
        if (tags == null || tags.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<Namespace, List<Namespace>> out = new LinkedHashMap<>();
        for (Map.Entry<Namespace, List<Namespace>> entry : tags.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                out.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
        }
        return Map.copyOf(out);
    }

    private static Map<String, List<RecipeEntry<?>>> copyExplicitEntries(Map<String, List<RecipeEntry<?>>> entries) {
        if (entries == null || entries.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, List<RecipeEntry<?>>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<RecipeEntry<?>>> entry : entries.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                out.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
        }
        return Map.copyOf(out);
    }

    private static DatabaseContext buildContextFromApi() {
        try {
            RecipeApi api = RecipeApi.instance();
            FileRecipeDatabaseRepository repository = new FileRecipeDatabaseRepository(defaultRepositoryRoot());
            RecipeDatabaseWorkspace workspace = repository.loadWorkspace();
            List<RecipeSystem<?>> systems = new ArrayList<>();
            Map<Namespace, List<Namespace>> systemTags = new HashMap<>();
            for (RecipeSystem<?> system : api.allSystems()) {
                systems.add(system);
                ArrayList<Namespace> tags = new ArrayList<>();
                api.getSystemTags(system.systemId()).forEach(tags::add);
                if (!tags.isEmpty()) {
                    systemTags.put(system.systemId(), List.copyOf(tags));
                }
            }
            return workspaceContext(workspace, systems, systemTags, Map.of(), repository).withAsyncIndexBuild(true);
        } catch (RuntimeException exception) {
            logger.error("Failed to initialize recipe database browser context", exception);
            return fixedContext(RecipeDatabaseIndex.ofRecords(List.of()));
        }
    }

    private static List<ProjectionContextOption<?>> projectionContextOptionsFromApi() {
        try {
            ArrayList<ProjectionContextOption<?>> out = new ArrayList<>();
            RecipeApi.instance().projectionContextOptions().forEach(out::add);
            return List.copyOf(out);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static List<ProjectionPlugin> projectionPluginsFromApi() {
        try {
            ArrayList<ProjectionPlugin> out = new ArrayList<>();
            RecipeApi.instance().projectionPlugins().forEach(out::add);
            return List.copyOf(out);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    public static Path defaultRepositoryRoot() {
        return FMLPaths.CONFIGDIR.get().resolve("cirrus").resolve("databases");
    }

    private record DatabaseContext(
        RecipeDatabaseIndex index,
        RecipeDatabaseWorkspace workspace,
        @Nullable FileRecipeDatabaseRepository repository,
        List<RecipeSystem<?>> systems,
        Map<Namespace, List<Namespace>> systemTags,
        Map<String, List<RecipeEntry<?>>> explicitEntries,
        List<ProjectionPlugin> projectionPlugins,
        List<ProjectionContextOption<?>> projectionContextOptions,
        ExecutionContext globalProjectionContext,
        @Nullable CalculatorProjectionContext calculatorProjectionContext,
        @Nullable Runnable recipeDetailBackAction,
        DatabasePageChrome pageChrome,
        boolean databaseScopedIndex,
        boolean asyncIndexBuild
    ) {
        private DatabaseContext {
            Checks.checkNotNull(globalProjectionContext, "globalProjectionContext");
            Checks.checkNotNull(pageChrome, "pageChrome");
        }

        private DatabaseContext withCalculatorProjectionContext(
            CalculatorProjectionContext calculatorProjectionContext
        ) {
            return new DatabaseContext(
                index,
                workspace,
                repository,
                systems,
                systemTags,
                explicitEntries,
                projectionPlugins,
                projectionContextOptions,
                globalProjectionContext,
                Checks.checkNotNull(calculatorProjectionContext, "calculatorProjectionContext"),
                recipeDetailBackAction,
                pageChrome,
                databaseScopedIndex,
                asyncIndexBuild
            );
        }

        private DatabaseContext withRecipeDetailBackAction(Runnable recipeDetailBackAction) {
            return new DatabaseContext(
                index,
                workspace,
                repository,
                systems,
                systemTags,
                explicitEntries,
                projectionPlugins,
                projectionContextOptions,
                globalProjectionContext,
                calculatorProjectionContext,
                Checks.checkNotNull(recipeDetailBackAction, "recipeDetailBackAction"),
                pageChrome,
                databaseScopedIndex,
                asyncIndexBuild
            );
        }

        private DatabaseContext withPageChrome(DatabasePageChrome pageChrome) {
            return new DatabaseContext(
                index,
                workspace,
                repository,
                systems,
                systemTags,
                explicitEntries,
                projectionPlugins,
                projectionContextOptions,
                globalProjectionContext,
                calculatorProjectionContext,
                recipeDetailBackAction,
                Checks.checkNotNull(pageChrome, "pageChrome"),
                databaseScopedIndex,
                asyncIndexBuild
            );
        }

        private DatabaseContext withAsyncIndexBuild(boolean asyncIndexBuild) {
            return new DatabaseContext(
                index,
                workspace,
                repository,
                systems,
                systemTags,
                explicitEntries,
                projectionPlugins,
                projectionContextOptions,
                globalProjectionContext,
                calculatorProjectionContext,
                recipeDetailBackAction,
                pageChrome,
                databaseScopedIndex,
                asyncIndexBuild
            );
        }

        private DatabaseContext withFixedIndex(RecipeDatabaseIndex index) {
            return new DatabaseContext(
                Checks.checkNotNull(index, "index"),
                workspace,
                repository,
                systems,
                systemTags,
                explicitEntries,
                projectionPlugins,
                projectionContextOptions,
                globalProjectionContext,
                calculatorProjectionContext,
                recipeDetailBackAction,
                pageChrome,
                false,
                false
            );
        }
    }

    private enum DatabasePageChrome {
        databaseBrowser(true), projectionDetail(false);

        private final boolean browserToolbar;

        DatabasePageChrome(boolean browserToolbar) {
            this.browserToolbar = browserToolbar;
        }

        private boolean browserToolbar() {
            return browserToolbar;
        }
    }

    private record ScrollSnapshot(float x, float y) {}

    private static final class DatabaseIndexBuildProgress implements RecipeDatabaseIndex.BuildProgress {
        private volatile RecipeDatabaseIndex.BuildPhase phase = RecipeDatabaseIndex.BuildPhase.queued;
        private volatile int done;
        private volatile int total;

        @Override
        public void update(RecipeDatabaseIndex.BuildPhase phase, int done, int total) {
            this.phase = phase == null ? RecipeDatabaseIndex.BuildPhase.queued : phase;
            this.done = Math.max(0, done);
            this.total = Math.max(0, total);
        }

        private String text() {
            String phaseKey = switch (phase) {
                case queued -> "cirrus.ui.calculator.database.phase.queued";
                case resolvingExplicit -> "cirrus.ui.calculator.database.phase.resolving_saved";
                case buildingCatalog -> "cirrus.ui.calculator.database.phase.building_catalog";
                case buildingActive -> "cirrus.ui.calculator.database.phase.building_active";
                case collecting -> "cirrus.ui.calculator.database.phase.collecting";
                case resolvingRecords -> "cirrus.ui.calculator.database.phase.resolving";
                case dedupingRecords -> "cirrus.ui.calculator.database.phase.deduping";
                case buildingSearchIndex -> "cirrus.ui.calculator.database.phase.building_search";
                case done -> "cirrus.ui.calculator.database.phase.done";
            };
            String label = Component.translatable(phaseKey).getString();
            int currentTotal = total;
            if (currentTotal > 0) {
                return CirrusLangs.Calculator.Database.indexing.component().getString() + " - " + label + " "
                        + Math.min(done, currentTotal) + "/" + currentTotal;
            }
            return CirrusLangs.Calculator.Database.indexing.component().getString() + " - " + label;
        }
    }

    private record IndexBuildResult(
        long requestId,
        boolean includeSystemCatalog,
        RecipeDatabaseIndex systemCatalogIndex,
        RecipeDatabaseIndex activeIndex,
        Map<String, List<RecipeEntry<?>>> explicitEntries
    ) {}

    private record QueryBuildResult(
        long requestId,
        String query,
        SortMode sortMode,
        SortDirection sortDirection,
        boolean invalidQuery,
        int visibleResultCount,
        List<ResultCategoryBucket> buckets,
        @Nullable ScrollSnapshot scrollToRestore
    ) {
        private static QueryBuildResult invalid(
            long requestId,
            String query,
            SortMode sortMode,
            SortDirection sortDirection,
            @Nullable ScrollSnapshot scrollToRestore
        ) {
            return new QueryBuildResult(requestId, query, sortMode, sortDirection, true, 0, List.of(), scrollToRestore);
        }

        private static QueryBuildResult results(
            long requestId,
            String query,
            SortMode sortMode,
            SortDirection sortDirection,
            int visibleResultCount,
            List<ResultCategoryBucket> buckets,
            @Nullable ScrollSnapshot scrollToRestore
        ) {
            return new QueryBuildResult(
                requestId,
                query,
                sortMode,
                sortDirection,
                false,
                visibleResultCount,
                List.copyOf(buckets),
                scrollToRestore
            );
        }
    }

    private static final class SystemSourceSuggestionSource implements SearchSuggestionSource {
        private final List<String> candidates;

        private SystemSourceSuggestionSource(List<RecipeSystem<?>> systems) {
            ArrayList<String> out = new ArrayList<>();
            for (RecipeSystem<?> system : systems) {
                Namespace id = system.systemId();
                addCandidate(out, id.toString());
                addCandidate(out, id.root());
                addCandidate(out, id.path());
            }
            out.sort(String::compareTo);
            this.candidates = List.copyOf(out);
        }

        @Override
        public List<SearchSuggestion> suggest(String query, int cursor, int limit) {
            int max = Math.max(0, limit);
            if (max == 0) {
                return List.of();
            }
            String input = query == null ? "" : query;
            int clampedCursor = Math.clamp(cursor, 0, input.length());
            int start = systemQueryTokenStart(input, clampedCursor);
            int end = systemQueryTokenEnd(input, clampedCursor);
            String prefix = input.substring(start, clampedCursor).toLowerCase(Locale.ROOT);
            ArrayList<SearchSuggestion> out = new ArrayList<>(Math.min(max, candidates.size()));
            for (String candidate : candidates) {
                String lower = candidate.toLowerCase(Locale.ROOT);
                if (!prefix.isEmpty() && !SearchTexts.contains(lower, prefix)) {
                    continue;
                }
                out.add(new SearchSuggestion(candidate, candidate, start, end));
                if (out.size() >= max) {
                    break;
                }
            }
            return List.copyOf(out);
        }

        private static void addCandidate(ArrayList<String> out, String value) {
            if (value == null || value.isBlank() || out.contains(value)) {
                return;
            }
            out.add(value);
        }

        private static int systemQueryTokenStart(String input, int cursor) {
            int start = Math.max(0, Math.min(cursor, input.length()));
            while (start > 0 && !Character.isWhitespace(input.charAt(start - 1))) {
                start--;
            }
            return start;
        }

        private static int systemQueryTokenEnd(String input, int cursor) {
            int end = Math.max(0, Math.min(cursor, input.length()));
            while (end < input.length() && !Character.isWhitespace(input.charAt(end))) {
                end++;
            }
            return end;
        }
    }

    private static final class TextureIconWidget extends Widget {
        private final SizedTexture icon;

        private TextureIconWidget(SizedTexture icon, int size) {
            this.icon = icon;
            useStyle(sizeOf(size, size), flexShrink(0));
        }

        @Override
        protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
            super.renderInternal(canvas, mouseX, mouseY, partialTicks);
            if (icon == null) {
                return;
            }
            SizedTexture resolved = CirrusThemeIcons.resolveSized(icon, this);
            int x = Math.max(0, (width() - resolved.width()) / 2);
            int y = Math.max(0, (height() - resolved.height()) / 2);
            canvas.texture(resolved, x, y, resolved.width(), resolved.height());
        }
    }

    private enum ViewMode {
        grid(CirrusLangs.Calculator.Database.viewGrid, CirrusLangs.Calculator.Database.viewGridDesc),
        list(
            CirrusLangs.Calculator.Database.viewList,
            CirrusLangs.Calculator.Database.viewListDesc
        );

        private final LangEntry label;
        private final LangEntry description;

        ViewMode(LangEntry label, LangEntry description) {
            this.label = label;
            this.description = description;
        }

        private LangEntry labelEntry() {
            return label;
        }

        private LangEntry descriptionEntry() {
            return description;
        }
    }

    private enum SortMode {
        relevance(
            CirrusLangs.Calculator.Database.sortRelevance,
            CirrusTextures.Icon.Calc.Sort.number,
            CirrusTextures.Icon.Calc.Sort.numberPressed
        ),
        name(
            CirrusLangs.Calculator.Database.sortName,
            CirrusTextures.Icon.Calc.Sort.id,
            CirrusTextures.Icon.Calc.Sort.idPressed
        ),
        database(
            CirrusLangs.Calculator.Database.sortDatabase,
            CirrusTextures.Icon.databaseUnselect,
            CirrusTextures.Icon.databaseSelect
        ),
        system(
            CirrusLangs.Calculator.Database.sortSystem,
            CirrusTextures.Icon.contextUnselect,
            CirrusTextures.Icon.contextSelect
        );

        private final LangEntry label;
        private final SizedTexture icon;
        private final SizedTexture hoverIcon;

        SortMode(LangEntry label, SizedTexture icon, SizedTexture hoverIcon) {
            this.label = label;
            this.icon = icon;
            this.hoverIcon = hoverIcon;
        }

        private Component label() {
            return label.component();
        }

        private SizedTexture icon() {
            return icon;
        }

        private SizedTexture hoverIcon() {
            return hoverIcon;
        }
    }

    private enum SortDirection {
        ascending(CirrusLangs.Calculator.Database.sortAscending),
        descending(
            CirrusLangs.Calculator.Database.sortDescending
        );

        private final LangEntry label;

        SortDirection(LangEntry label) {
            this.label = label;
        }

        private LangEntry labelEntry() {
            return label;
        }
    }

    private enum ResultCardAction {
        setCalculatorTarget(
            0,
            CirrusTextures.Icon.calculatorTarget,
            CirrusLangs.Calculator.Database.actionSetCalculator
        ), setExecutionTarget(1, CirrusTextures.Icon.start, CirrusLangs.Calculator.Database.actionSetExecution);

        private static final ResultCardAction[] buttons = {setCalculatorTarget, setExecutionTarget};

        private final int buttonIndex;
        private final SizedTexture icon;
        private final LangEntry label;

        ResultCardAction(int buttonIndex, SizedTexture icon, LangEntry label) {
            this.buttonIndex = buttonIndex;
            this.icon = icon;
            this.label = label;
        }

        private int buttonIndex() {
            return buttonIndex;
        }

        private SizedTexture icon() {
            return icon;
        }

        private LangEntry labelEntry() {
            return label;
        }

        private static ResultCardAction[] buttons() {
            return buttons;
        }
    }
}
