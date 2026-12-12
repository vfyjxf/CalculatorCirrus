package dev.vfyjxf.cirrus.api.recipe.machine;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.MachineConstraint;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * {@link MachineEntry} representing a composite in-world interaction mechanism that is not backed
 * by a single physical machine block or fluid medium (such as right-clicking blocks in-world with
 * tools/items, passive environmental aging, or custom mod rituals).
 *
 * <p>Interactions whose actual workstation/medium IS a physical block or fluid (for example,
 * filling bottles or hardening concrete in {@code minecraft:water}) should use a concrete
 * {@link StackMachineEntry} / {@link ItemMachineEntry} instead so the planner resolves and
 * provisions that medium normally.
 *
 * <p>{@link #toItemStack()} and {@link #contentKey()} intentionally remain empty so facility
 * registries and planner provisioning never mistake the visual icon stack for a craftable physical
 * machine block.
 */
public final class WorldInteractionMachineEntry implements MachineEntry {

    /**
     * High-level interaction mechanism represented by a {@link WorldInteractionMachineEntry}.
     */
    public enum InteractionKind {
        /** Right-clicking a block or surface in-world with a tool, item, or container. */
        blockRightClick,
        /** Passive environmental transformation over time or world exposure. */
        environmental,
        /** Custom mod-defined in-world scene, ritual, or interaction. */
        custom
    }

    private final Namespace id;
    private final InteractionKind interactionKind;
    private final Component displayName;
    private final @Nullable Component interactionHint;
    private final @Nullable ContentStack<?, ?> iconStack;
    private final MachineConstraint constraint;
    private final boolean requiresProvisioning;

    private WorldInteractionMachineEntry(
        Namespace id,
        InteractionKind interactionKind,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ContentStack<?, ?> iconStack,
        MachineConstraint constraint,
        boolean requiresProvisioning
    ) {
        this.id = Checks.checkNotNull(id, "id");
        this.interactionKind = Checks.checkNotNull(interactionKind, "interactionKind");
        this.displayName = Checks.checkNotNull(displayName, "displayName");
        this.interactionHint = interactionHint;
        this.iconStack = normalizeIcon(iconStack);
        this.constraint = Checks.checkNotNull(constraint, "constraint");
        this.requiresProvisioning = requiresProvisioning;
    }

    private static @Nullable ContentStack<?, ?> normalizeIcon(@Nullable ContentStack<?, ?> stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ContentStack<?, ?> normalized = stack.normalize();
        return normalized.isEmpty() ? null : normalized;
    }

    private static @Nullable ContentStack<?, ?> fromItemIcon(@Nullable ItemStack icon) {
        if (icon == null || icon.isEmpty()) {
            return null;
        }
        return normalizeIcon(ContentStack.fromStack(icon.copyWithCount(1)));
    }

    /**
     * Creates a world-interaction entry representing a custom scene or composite interaction.
     */
    public static WorldInteractionMachineEntry of(Namespace id, Component displayName, @Nullable ItemStack icon) {
        return of(id, InteractionKind.custom, displayName, null, fromItemIcon(icon), MachineConstraint.empty, false);
    }

    public static WorldInteractionMachineEntry of(
        Namespace id,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ItemStack icon
    ) {
        return of(
            id,
            InteractionKind.custom,
            displayName,
            interactionHint,
            fromItemIcon(icon),
            MachineConstraint.empty,
            false
        );
    }

    public static WorldInteractionMachineEntry of(
        Namespace id,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ItemStack icon,
        MachineConstraint constraint,
        boolean requiresProvisioning
    ) {
        return of(
            id,
            InteractionKind.custom,
            displayName,
            interactionHint,
            fromItemIcon(icon),
            constraint,
            requiresProvisioning
        );
    }

    public static WorldInteractionMachineEntry of(
        Namespace id,
        InteractionKind interactionKind,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ContentStack<?, ?> iconStack,
        MachineConstraint constraint,
        boolean requiresProvisioning
    ) {
        return new WorldInteractionMachineEntry(
            id,
            interactionKind,
            displayName,
            interactionHint,
            iconStack,
            constraint,
            requiresProvisioning
        );
    }

    /**
     * Convenience factory for composite right-click-on-block world interactions.
     */
    public static WorldInteractionMachineEntry blockRightClick(
        Namespace id,
        String titleKey,
        @Nullable String hintKey,
        @Nullable ItemStack icon
    ) {
        return translatable(id, InteractionKind.blockRightClick, titleKey, hintKey, fromItemIcon(icon));
    }

    /**
     * Convenience factory for passive environmental / aging world interactions.
     */
    public static WorldInteractionMachineEntry environmental(
        Namespace id,
        String titleKey,
        @Nullable String hintKey,
        @Nullable ItemStack icon
    ) {
        return translatable(id, InteractionKind.environmental, titleKey, hintKey, fromItemIcon(icon));
    }

    /**
     * Convenience factory for "use X to interact with Y" in-world right-click interactions
     * (e.g., using an axe on logs, honeycomb on copper, or a shovel on dirt).
     */
    public static WorldInteractionMachineEntry interactWith(
        Namespace id,
        Component displayName,
        ItemStack actorIcon,
        Component actorLabel,
        Component targetLabel
    ) {
        Checks.checkNotNull(actorLabel, "actorLabel");
        Checks.checkNotNull(targetLabel, "targetLabel");
        Component hint = Component.translatable(
            "cirrus.machine.world_interaction.interact_with",
            actorLabel,
            targetLabel
        );
        return of(
            id,
            InteractionKind.blockRightClick,
            displayName,
            hint,
            fromItemIcon(actorIcon),
            MachineConstraint.empty,
            false
        );
    }

    public static WorldInteractionMachineEntry translatable(
        Namespace id,
        String titleKey,
        @Nullable String hintKey,
        @Nullable ItemStack icon
    ) {
        return translatable(id, InteractionKind.custom, titleKey, hintKey, fromItemIcon(icon));
    }

    public static WorldInteractionMachineEntry translatable(
        Namespace id,
        InteractionKind interactionKind,
        String titleKey,
        @Nullable String hintKey,
        @Nullable ContentStack<?, ?> iconStack
    ) {
        Checks.checkNotNull(titleKey, "titleKey");
        Component hint = hintKey == null || hintKey.isBlank() ? null : Component.translatable(hintKey);
        return of(
            id,
            interactionKind,
            Component.translatable(titleKey),
            hint,
            iconStack,
            MachineConstraint.empty,
            false
        );
    }

    public Namespace id() {
        return id;
    }

    public InteractionKind interactionKind() {
        return interactionKind;
    }

    public Component displayName() {
        return displayName;
    }

    /**
     * Optional localized description of how this in-world interaction is performed
     * (for example, "Right-click a block in-world with a tool, item, or container").
     */
    public Optional<Component> interactionHint() {
        return Optional.ofNullable(interactionHint);
    }

    /**
     * Returns a defensive copy of the visual item icon stack, or {@link ItemStack#EMPTY} if no
     * item icon is configured.
     */
    public ItemStack icon() {
        if (iconStack == null || iconStack.isEmpty() || !iconStack.isItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack item = iconStack.<Item, ItemStack>cast().value();
        return item.isEmpty() ? ItemStack.EMPTY : item.copy();
    }

    /**
     * Returns the visual icon as a normalized {@link ContentStack} (item, fluid, or modded stack)
     * for UI rendering.
     */
    public Optional<ContentStack<?, ?>> iconStack() {
        if (iconStack == null || iconStack.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(iconStack.copy());
    }

    /**
     * Whether the planner should treat this entry as requiring setup/provisioning.
     * Defaults to {@code false} for local in-world interactions.
     */
    public boolean requiresProvisioning() {
        return requiresProvisioning;
    }

    @Override
    public boolean isEmpty() {
        return false;
    }

    @Override
    public MachineConstraint constraint() {
        return constraint;
    }

    @Override
    public ItemStack toItemStack() {
        return ItemStack.EMPTY;
    }

    @Override
    public Optional<StackKey> contentKey() {
        return Optional.empty();
    }

    @Override
    public String canonicalKey() {
        return "world_interaction:" + id;
    }

    @Override
    public boolean matches(MachineEntry required) {
        Objects.requireNonNull(required, "required");
        return this.equals(required);
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) return true;
        if (!(object instanceof WorldInteractionMachineEntry that)) return false;
        return Objects.equals(id, that.id) && Objects.equals(constraint, that.constraint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, constraint);
    }

    @Override
    public String toString() {
        return "WorldInteractionMachineEntry[" + id + "]";
    }
}
