package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.crafting.ArmorDyeRecipe;
import net.minecraft.world.item.crafting.BannerDuplicateRecipe;
import net.minecraft.world.item.crafting.BookCloningRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.DecoratedPotRecipe;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.FireworkStarFadeRecipe;
import net.minecraft.world.item.crafting.FireworkStarRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.MapCloningRecipe;
import net.minecraft.world.item.crafting.MapExtendingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RepairItemRecipe;
import net.minecraft.world.item.crafting.ShieldDecorationRecipe;
import net.minecraft.world.item.crafting.ShulkerBoxColoring;
import net.minecraft.world.item.crafting.SuspiciousStewRecipe;
import net.minecraft.world.item.crafting.TippedArrowRecipe;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Built-in {@link RecipeSystemExtension} for {@link CraftingRecipeSystem} accurately modeling
 * vanilla Minecraft {@link CustomRecipe}s (grid shapes, {@link ComponentInheritanceSpec}, cloning/
 * dynamic constraints, and screening hints) while keeping {@link CraftingRecipeSystem} free of
 * special-case branching.
 */
public final class VanillaSpecialCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace id = CirrusNamespaces.ofMod("recipe/extension/vanilla_special_crafting");

    private static final Set<ExtensionAspect> declaredAspects = Set.of(
        ExtensionAspect.parseOverride,
        ExtensionAspect.recipeConstraint,
        ExtensionAspect.screeningHints
    );

    private static final RecipeScreeningHints dynamicCloningHints = RecipeScreeningHints.builder()
            .discouraged()
            .penalty(300)
            .reasonKey("cirrus.screening.special_cloning_crafting")
            .build();

    private static final RecipeScreeningHints dynamicComponentHints = RecipeScreeningHints.builder()
            .targetOnly()
            .penalty(500)
            .reasonKey("cirrus.screening.special_dynamic_crafting")
            .build();

    private static final RecipeScreeningHints repairDisabledHints = RecipeScreeningHints.builder()
            .disabledByDefault()
            .penalty(1000)
            .reasonKey("cirrus.screening.special_dynamic_crafting")
            .build();

    private static final List<Item> allDyes = List.of(
        Items.WHITE_DYE,
        Items.ORANGE_DYE,
        Items.MAGENTA_DYE,
        Items.LIGHT_BLUE_DYE,
        Items.YELLOW_DYE,
        Items.LIME_DYE,
        Items.PINK_DYE,
        Items.GRAY_DYE,
        Items.LIGHT_GRAY_DYE,
        Items.CYAN_DYE,
        Items.PURPLE_DYE,
        Items.BLUE_DYE,
        Items.BROWN_DYE,
        Items.GREEN_DYE,
        Items.RED_DYE,
        Items.BLACK_DYE
    );

    private static final List<Item> allShulkerBoxes = List.of(
        Items.SHULKER_BOX,
        Items.WHITE_SHULKER_BOX,
        Items.ORANGE_SHULKER_BOX,
        Items.MAGENTA_SHULKER_BOX,
        Items.LIGHT_BLUE_SHULKER_BOX,
        Items.YELLOW_SHULKER_BOX,
        Items.LIME_SHULKER_BOX,
        Items.PINK_SHULKER_BOX,
        Items.GRAY_SHULKER_BOX,
        Items.LIGHT_GRAY_SHULKER_BOX,
        Items.CYAN_SHULKER_BOX,
        Items.PURPLE_SHULKER_BOX,
        Items.BLUE_SHULKER_BOX,
        Items.BROWN_SHULKER_BOX,
        Items.GREEN_SHULKER_BOX,
        Items.RED_SHULKER_BOX,
        Items.BLACK_SHULKER_BOX
    );

    private static final RecipeConstraint<RecipeHolder<CraftingRecipe>> bookCloningConstraint = (RecipeEntry<RecipeHolder<CraftingRecipe>> entry, InputContent expect, ContentVariant actual) -> {
        if (!RecipeConstraint.<RecipeHolder<CraftingRecipe>>ingredientConstraint().satisfy(entry, expect, actual)) {
            return false;
        }
        if (actual instanceof ContentStack<?, ?> cs && cs.value() instanceof ItemStack stack && stack.is(Items.WRITTEN_BOOK)) {
            WrittenBookContent content = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
            return content == null || content.generation() < 2;
        }
        return true;
    };

    private static final RecipeConstraint<RecipeHolder<CraftingRecipe>> shieldDecorationConstraint = (RecipeEntry<RecipeHolder<CraftingRecipe>> entry, InputContent expect, ContentVariant actual) -> {
        if (!RecipeConstraint.<RecipeHolder<CraftingRecipe>>ingredientConstraint().satisfy(entry, expect, actual)) {
            return false;
        }
        if (actual instanceof ContentStack<?, ?> cs && cs.value() instanceof ItemStack stack && stack.is(Items.SHIELD)) {
            BannerPatternLayers layers = stack.get(DataComponents.BANNER_PATTERNS);
            return (layers == null || layers.layers().isEmpty()) && stack.get(DataComponents.BASE_COLOR) == null;
        }
        return true;
    };

    @Override
    public Namespace extensionId() {
        return id;
    }

    @Override
    public ExtensionOrder order() {
        return ExtensionOrder.early();
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return declaredAspects;
    }

    @Override
    public boolean matches(RecipeHolder<CraftingRecipe> recipe) {
        return recipe != null && recipe.value() instanceof CustomRecipe;
    }

    @Override
    public ParseDecision resolveOverride(ExtensionContext<RecipeHolder<CraftingRecipe>> context, RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        RecipeEntry<RecipeHolder<CraftingRecipe>> entry = context.entry(holder);
        return switch (recipe) {
            case FireworkRocketRecipe ignored -> ParseDecision.resolved(buildFireworkRocket(entry));
            case DecoratedPotRecipe ignored -> ParseDecision.resolved(buildDecoratedPot(entry));
            case TippedArrowRecipe ignored -> ParseDecision.resolved(buildTippedArrow(entry));
            case SuspiciousStewRecipe ignored -> ParseDecision.resolved(buildSuspiciousStew(entry));
            case MapCloningRecipe ignored -> ParseDecision.resolved(buildMapCloning(entry));
            case MapExtendingRecipe ignored -> ParseDecision.resolved(buildMapExtending(entry));
            case BookCloningRecipe ignored -> ParseDecision.resolved(buildBookCloning(entry));
            case BannerDuplicateRecipe ignored -> ParseDecision.resolved(buildBannerDuplicate(entry));
            case ShieldDecorationRecipe ignored -> ParseDecision.resolved(buildShieldDecoration(entry));
            case ShulkerBoxColoring ignored -> ParseDecision.resolved(buildShulkerBoxColoring(entry));
            case ArmorDyeRecipe ignored -> ParseDecision.resolved(buildArmorDye(entry));
            case FireworkStarRecipe ignored -> ParseDecision.resolved(buildFireworkStar(entry));
            case FireworkStarFadeRecipe ignored -> ParseDecision.resolved(buildFireworkStarFade(entry));
            case RepairItemRecipe ignored -> ParseDecision.rejected(
                ResolveError.unsupported,
                Component.literal("Dynamic durability repair crafting is excluded from production planning")
            );
            default -> ParseDecision.pass();
        };
    }

    @Override
    public @Nullable RoutingRecipeView routingViewOverride(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder
    ) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof FireworkRocketRecipe) {
            return new RoutingRecipeView(
                List.of(
                    InputContent.fromItemStack(new ItemStack(Items.PAPER), 1),
                    InputContent.fromItemStack(new ItemStack(Items.GUNPOWDER), 1)
                ),
                List.of(flightOneFireworkOutput())
            );
        }
        if (recipe instanceof DecoratedPotRecipe) {
            InputContent potIngredient = InputContent.fromItemTag(ItemTags.DECORATED_POT_INGREDIENTS, 1);
            return new RoutingRecipeView(
                List.of(potIngredient, potIngredient, potIngredient, potIngredient),
                List.of(OutputContent.fromItemStack(new ItemStack(Items.DECORATED_POT)))
            );
        }
        // Component-inheriting / dynamic special recipes route through full projection resolution.
        return null;
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(
        RecipeHolder<CraftingRecipe> holder
    ) {
        return switch (holder.value()) {
            case TippedArrowRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("tipped_arrow_potion"),
                    Component.literal("Output arrows inherit PotionContents from the center Lingering Potion")
                )
            );
            case SuspiciousStewRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("suspicious_stew_flower"),
                    Component.literal("Stew status effect is determined by the chosen small flower")
                )
            );
            case MapCloningRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(
                    constraintId("map_cloning_id"),
                    Component.literal("Cloned maps inherit MapId from the source filled map")
                )
            );
            case MapExtendingRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("map_extending_scale"),
                    Component.literal("Requires an unlocked filled map below maximum zoom scale (4)")
                )
            );
            case BookCloningRecipe ignored -> ConstraintContribution.combine(
                bookCloningConstraint,
                RecipeConstraintDescriptor.opaque(
                    constraintId("book_cloning_generation"),
                    Component.literal("Original written book must have generation < 2 (original or copy of original)")
                )
            );
            case BannerDuplicateRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("banner_duplicate_color"),
                    Component.literal("Both banners must share base color; source requires 1-6 patterns and target must be blank")
                )
            );
            case ShieldDecorationRecipe ignored -> ConstraintContribution.combine(
                shieldDecorationConstraint,
                RecipeConstraintDescriptor.opaque(
                    constraintId("shield_decoration_blank"),
                    Component.literal("Input shield must have no existing banner pattern")
                )
            );
            case ShulkerBoxColoring ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("shulker_box_coloring"),
                    Component.literal("Preserves container contents while recoloring according to the dye")
                )
            );
            case ArmorDyeRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("armor_dye_color"),
                    Component.literal("Blends dye color into the armor's DyedColor component")
                )
            );
            case FireworkStarRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("firework_star_modifiers"),
                    Component.literal("Optional shape and trail/twinkle modifiers alter FireworkExplosion data")
                )
            );
            case FireworkStarFadeRecipe ignored -> ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    constraintId("firework_star_fade"),
                    Component.literal("Appends fade colors onto an existing Firework Star")
                )
            );
            default -> null;
        };
    }

    @Override
    public RecipeScreeningHints screeningHints(RecipeHolder<CraftingRecipe> holder) {
        return switch (holder.value()) {
            case MapCloningRecipe ignored -> dynamicCloningHints;
            case BookCloningRecipe ignored -> dynamicCloningHints;
            case BannerDuplicateRecipe ignored -> dynamicCloningHints;
            case TippedArrowRecipe ignored -> dynamicComponentHints;
            case SuspiciousStewRecipe ignored -> dynamicComponentHints;
            case MapExtendingRecipe ignored -> dynamicComponentHints;
            case ShieldDecorationRecipe ignored -> dynamicComponentHints;
            case ShulkerBoxColoring ignored -> dynamicComponentHints;
            case ArmorDyeRecipe ignored -> dynamicComponentHints;
            case FireworkStarRecipe ignored -> dynamicComponentHints;
            case FireworkStarFadeRecipe ignored -> dynamicComponentHints;
            case RepairItemRecipe ignored -> repairDisabledHints;
            default -> RecipeScreeningHints.empty();
        };
    }

    private static RecipeProjection buildFireworkRocket(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        return RecipeProjection.builder(entry)
                .input(InputContent.fromItemStack(new ItemStack(Items.PAPER), 1))
                .input(InputContent.fromItemStack(new ItemStack(Items.GUNPOWDER), 1))
                .output(flightOneFireworkOutput())
                .build();
    }

    private static OutputContent flightOneFireworkOutput() {
        ItemStack rocket = new ItemStack(Items.FIREWORK_ROCKET, 3);
        rocket.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
        return OutputContent.fromStack(ContentStack.fromStack(rocket), MatchStrategy.identityAndComponent);
    }

    private static RecipeProjection buildDecoratedPot(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        InputContent potIngredient = InputContent.fromItemTag(ItemTags.DECORATED_POT_INGREDIENTS, 1);
        return RecipeProjection.builder(entry)
                .inputGrid(3, 3)
                .inputCell(1, 0, potIngredient)
                .inputCell(0, 1, potIngredient)
                .inputCell(2, 1, potIngredient)
                .inputCell(1, 2, potIngredient)
                .output(OutputContent.fromItemStack(new ItemStack(Items.DECORATED_POT)))
                .build();
    }

    private static RecipeProjection buildTippedArrow(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress center = SlotAddress.inputGrid(1, 1, 3);
        InputContent arrow = InputContent.fromItemStack(new ItemStack(Items.ARROW), 1);
        InputContent potion = anyComponentItem(Items.LINGERING_POTION);
        RecipeProjection.Builder builder = RecipeProjection.builder(entry)
                .inputGrid(3, 3)
                .tag(ProjectionKeys.Tags.componentUpgrade);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                if (col == 1 && row == 1) {
                    builder.inputCell(
                        1,
                        1,
                        potion,
                        ProjectionAttributes.empty(),
                        ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                    );
                } else {
                    builder.inputCell(col, row, arrow);
                }
            }
        }
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritOnly(center, DataComponents.POTION_CONTENTS))
                .with(ProjectionKeys.upgradeSourceSlot, center);
        return builder
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.TIPPED_ARROW, 8)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildSuspiciousStew(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        return RecipeProjection.builder(entry)
                .input(InputContent.fromItemStack(new ItemStack(Items.BOWL), 1))
                .input(InputContent.fromItemStack(new ItemStack(Items.RED_MUSHROOM), 1))
                .input(InputContent.fromItemStack(new ItemStack(Items.BROWN_MUSHROOM), 1))
                .input(InputContent.fromItemTag(ItemTags.SMALL_FLOWERS, 1))
                .output(OutputContent.fromItemStack(new ItemStack(Items.SUSPICIOUS_STEW)))
                .build();
    }

    private static RecipeProjection buildMapCloning(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritOnly(source, DataComponents.MAP_ID))
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    anyComponentItem(Items.FILLED_MAP),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(InputContent.fromItemStack(new ItemStack(Items.MAP), 1))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.FILLED_MAP, 2)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildMapExtending(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress center = SlotAddress.inputGrid(1, 1, 3);
        InputContent paper = InputContent.fromItemStack(new ItemStack(Items.PAPER), 1);
        InputContent filledMap = anyComponentItem(Items.FILLED_MAP);
        RecipeProjection.Builder builder = RecipeProjection.builder(entry)
                .inputGrid(3, 3)
                .tag(ProjectionKeys.Tags.componentUpgrade);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                if (col == 1 && row == 1) {
                    builder.inputCell(
                        1,
                        1,
                        filledMap,
                        ProjectionAttributes.empty(),
                        ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                    );
                } else {
                    builder.inputCell(col, row, paper);
                }
            }
        }
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritOnly(center, DataComponents.MAP_ID))
                .with(ProjectionKeys.upgradeSourceSlot, center);
        return builder
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.FILLED_MAP)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildBookCloning(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(
                    ProjectionKeys.componentInheritance,
                    ComponentInheritanceSpec.inheritOnly(source, DataComponents.WRITTEN_BOOK_CONTENT)
                )
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    anyComponentItem(Items.WRITTEN_BOOK),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(InputContent.fromItemStack(new ItemStack(Items.WRITABLE_BOOK), 1))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.WRITTEN_BOOK, 2)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildBannerDuplicate(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(
                    ProjectionKeys.componentInheritance,
                    ComponentInheritanceSpec.inheritOnly(source, DataComponents.BANNER_PATTERNS)
                )
                .with(ProjectionKeys.upgradeSourceSlot, source);
        InputContent bannerTag = InputContent.fromItemTag(ItemTags.BANNERS, 1);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(bannerTag, ProjectionAttributes.empty(), ProjectionTags.of(ProjectionKeys.Tags.upgradeBase))
                .input(bannerTag)
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.WHITE_BANNER, 2)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildShieldDecoration(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritAll(source))
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    anyComponentItem(Items.SHIELD),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(InputContent.fromItemTag(ItemTags.BANNERS, 1))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.SHIELD)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildShulkerBoxColoring(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritAll(source))
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(itemsListInput(allShulkerBoxes), ProjectionAttributes.empty(), ProjectionTags.of(ProjectionKeys.Tags.upgradeBase))
                .input(itemsListInput(allDyes))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.SHULKER_BOX)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildArmorDye(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritAll(source))
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    InputContent.fromItemTag(ItemTags.DYEABLE, 1),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(itemsListInput(allDyes))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.LEATHER_CHESTPLATE)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static RecipeProjection buildFireworkStar(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        return RecipeProjection.builder(entry)
                .input(InputContent.fromItemStack(new ItemStack(Items.GUNPOWDER), 1))
                .input(itemsListInput(allDyes))
                .output(OutputContent.fromItemStack(new ItemStack(Items.FIREWORK_STAR)))
                .build();
    }

    private static RecipeProjection buildFireworkStarFade(RecipeEntry<RecipeHolder<CraftingRecipe>> entry) {
        SlotAddress source = SlotAddress.input(0);
        ProjectionAttributes outAttrs = ProjectionAttributes
                .of(ProjectionKeys.componentInheritance, ComponentInheritanceSpec.inheritAll(source))
                .with(ProjectionKeys.upgradeSourceSlot, source);
        return RecipeProjection.builder(entry)
                .tag(ProjectionKeys.Tags.componentUpgrade)
                .input(
                    anyComponentItem(Items.FIREWORK_STAR),
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                )
                .input(itemsListInput(allDyes))
                .output(
                    OutputContent.fromItemStack(new ItemStack(Items.FIREWORK_STAR)),
                    outAttrs,
                    ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                )
                .build();
    }

    private static InputContent anyComponentItem(Item item) {
        return InputContent.fromStack(ContentStack.fromStack(new ItemStack(item)), MatchStrategy.identity);
    }

    private static InputContent itemsListInput(List<Item> items) {
        ItemStack[] stacks = new ItemStack[items.size()];
        for (int i = 0; i < items.size(); i++) {
            stacks[i] = new ItemStack(items.get(i));
        }
        return InputContent.fromItemIngredient(Ingredient.of(stacks));
    }

    private static Namespace constraintId(String path) {
        return CirrusNamespaces.ofMod("recipe/constraint/" + path);
    }
}
