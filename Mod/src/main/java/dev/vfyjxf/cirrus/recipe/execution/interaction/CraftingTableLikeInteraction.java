package dev.vfyjxf.cirrus.recipe.execution.interaction;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionApi;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionContext;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionGuideResult;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionPerformResult;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionProbeResult;
import dev.vfyjxf.cirrus.api.recipe.execution.util.ExecutionGuidance;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.factory.Sets;

import java.util.Set;

/**
 * Default interaction adapter for crafting-grid style recipe execution, parameterized by grid
 * dimensions (e.g. 2x2 player inventory vs. 3x3 crafting table) and provided station facilities.
 */
public final class CraftingTableLikeInteraction implements InteractionApi {

    public static final String requiresCraftingTableSummaryKey = "cirrus.ui.execution.slot.pause.station.requires_crafting_table.summary";
    public static final String requiresCraftingTableDetailKey = "cirrus.ui.execution.slot.pause.station.requires_crafting_table.detail";
    public static final String wrongStationSummaryKey = "cirrus.ui.execution.slot.pause.station.wrong_station.summary";
    public static final String wrongStationDetailKey = "cirrus.ui.execution.slot.pause.station.wrong_station.detail";

    private final Namespace interactionId;
    private final boolean automaticPerformerAvailable;
    private final ExecutionGuidance guidance;
    private final int gridWidth;
    private final int gridHeight;
    private final Set<StackKey> providedFacilities;

    private CraftingTableLikeInteraction(
        Namespace interactionId,
        boolean automaticPerformerAvailable,
        ExecutionGuidance guidance,
        int gridWidth,
        int gridHeight,
        Set<StackKey> providedFacilities
    ) {
        this.interactionId = interactionId;
        this.automaticPerformerAvailable = automaticPerformerAvailable;
        this.guidance = guidance;
        this.gridWidth = Math.max(1, gridWidth);
        this.gridHeight = Math.max(1, gridHeight);
        this.providedFacilities = providedFacilities == null ? Set.of() : Set.copyOf(providedFacilities);
    }

    //region factories

    public static CraftingTableLikeInteraction automatic(Namespace interactionId) {
        return automatic(interactionId, 3, 3, defaultFacilitiesFor(interactionId));
    }

    public static CraftingTableLikeInteraction automatic(
        Namespace interactionId,
        int gridWidth,
        int gridHeight,
        Set<StackKey> providedFacilities
    ) {
        return new CraftingTableLikeInteraction(
            interactionId,
            true,
            ExecutionGuidance.simple(Component.translatable("cirrus.ui.execution.slot.automatic.available")),
            gridWidth,
            gridHeight,
            providedFacilities
        );
    }

    public static CraftingTableLikeInteraction guided(Namespace interactionId, ExecutionGuidance guidance) {
        return new CraftingTableLikeInteraction(
            interactionId,
            false,
            guidance,
            3,
            3,
            defaultFacilitiesFor(interactionId)
        );
    }

    private static Set<StackKey> defaultFacilitiesFor(Namespace interactionId) {
        if (CraftingGridCapability.craftingTableInteractionId.equals(interactionId)) {
            try {
                return Set.of(StackKey.ofItem(Items.CRAFTING_TABLE));
            } catch (RuntimeException | LinkageError ignored) {
                return Set.of();
            }
        }
        return Set.of();
    }

    //endregion

    //region interaction

    @Override
    public InteractionProbeResult probe(RecipeEntry<?> recipe) {
        CraftingGridCapability.FitCheck check = CraftingGridCapability.check(recipe, gridWidth, gridHeight);
        if (check.supported()) {
            return new InteractionProbeResult.Supported(interactionId, automaticPerformerAvailable, false);
        }
        if (check.fit() == CraftingGridCapability.GridFit.requires3x3) {
            return new InteractionProbeResult.Unsupported(
                new ExecutionGuidance(
                    Component.translatable(requiresCraftingTableSummaryKey),
                    Component.translatable(requiresCraftingTableDetailKey),
                    Lists.immutable.empty(),
                    Sets.immutable.empty()
                )
            );
        }
        return new InteractionProbeResult.Unsupported(
            new ExecutionGuidance(
                Component.translatable(wrongStationSummaryKey),
                Component.translatable(wrongStationDetailKey),
                Lists.immutable.empty(),
                Sets.immutable.empty()
            )
        );
    }

    @Override
    public Set<StackKey> providedFacilities() {
        return providedFacilities;
    }

    public int gridWidth() {
        return gridWidth;
    }

    public int gridHeight() {
        return gridHeight;
    }

    @Override
    public InteractionGuideResult guide(RecipeEntry<?> recipe) {
        return new InteractionGuideResult(guidance);
    }

    @Override
    public InteractionPerformResult perform(InteractionContext context) {
        if (automaticPerformerAvailable) {
            return new InteractionPerformResult.Performed();
        }
        return new InteractionPerformResult.ManualRequired(guidance);
    }

    @Override
    public int maxExecuteBatchSize(InteractionContext context) {
        int maxBatch = Math.max(1, context.times());
        for (var input : context.inputs()) {
            long totalAmount = Math.max(0L, input.amount());
            long perCraftAmount = totalAmount / Math.max(1, context.times());
            if (perCraftAmount <= 0L) {
                continue;
            }
            long stackLimit = maxStackLimit(input.input());
            long inputBatchLimit = stackLimit / perCraftAmount;
            if (inputBatchLimit <= 0L) {
                return 1;
            }
            maxBatch = Math.min(maxBatch, (int) Math.max(1L, inputBatchLimit));
        }
        return Math.max(1, maxBatch);
    }

    private static long maxStackLimit(InputContent input) {
        if (input instanceof StackContent<?, ?> stackContent && !stackContent.isEmpty()) {
            ContentStack<?, ?> content = stackContent.content();
            if (content.notEmpty() && content.isItem()) {
                ItemStack stack = content.<Item, ItemStack>cast().value();
                if (!stack.isEmpty()) {
                    return Math.max(1L, stack.getMaxStackSize());
                }
            }
        }
        return 64L;
    }

    //endregion
}
