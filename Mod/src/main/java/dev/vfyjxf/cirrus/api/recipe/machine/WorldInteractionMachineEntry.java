package dev.vfyjxf.cirrus.api.recipe.machine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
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
 * {@link MachineEntry} representing a specific in-world interaction target, scene, or tool-on-target
 * operation (such as interacting with a water body, stripping logs with an axe, waxing copper with
 * honeycomb, or custom mod-specific world interactions).
 *
 * <p>{@link #toItemStack()} and {@link #contentKey()} intentionally remain empty so facility
 * registries and planner provisioning never mistake the visual icon item for a craftable physical
 * machine block.
 */
public final class WorldInteractionMachineEntry implements MachineEntry {

    private final Namespace id;
    private final Component displayName;
    private final @Nullable Component interactionHint;
    private final ItemStack icon;
    private final MachineConstraint constraint;
    private final boolean requiresProvisioning;

    private WorldInteractionMachineEntry(
        Namespace id,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ItemStack icon,
        MachineConstraint constraint,
        boolean requiresProvisioning
    ) {
        this.id = Checks.checkNotNull(id, "id");
        this.displayName = Checks.checkNotNull(displayName, "displayName");
        this.interactionHint = interactionHint;
        this.icon = (icon == null || icon.isEmpty()) ? ItemStack.EMPTY : icon.copyWithCount(1);
        this.constraint = Checks.checkNotNull(constraint, "constraint");
        this.requiresProvisioning = requiresProvisioning;
    }

    /**
     * Creates a world-interaction entry representing a specific scene or environmental target
     * (for example, a water source, campfire area, or ritual spot).
     */
    public static WorldInteractionMachineEntry of(Namespace id, Component displayName, @Nullable ItemStack icon) {
        return new WorldInteractionMachineEntry(id, displayName, null, icon, MachineConstraint.empty, false);
    }

    public static WorldInteractionMachineEntry of(
        Namespace id,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ItemStack icon
    ) {
        return new WorldInteractionMachineEntry(id, displayName, interactionHint, icon, MachineConstraint.empty, false);
    }

    public static WorldInteractionMachineEntry of(
        Namespace id,
        Component displayName,
        @Nullable Component interactionHint,
        @Nullable ItemStack icon,
        MachineConstraint constraint,
        boolean requiresProvisioning
    ) {
        return new WorldInteractionMachineEntry(
            id,
            displayName,
            interactionHint,
            icon,
            constraint,
            requiresProvisioning
        );
    }

    /**
     * Convenience factory for "use X to interact with Y" in-world interactions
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
        return of(id, displayName, hint, actorIcon);
    }

    public static WorldInteractionMachineEntry translatable(
        Namespace id,
        String titleKey,
        @Nullable String hintKey,
        @Nullable ItemStack icon
    ) {
        Checks.checkNotNull(titleKey, "titleKey");
        Component hint = hintKey == null || hintKey.isBlank() ? null : Component.translatable(hintKey);
        return of(id, Component.translatable(titleKey), hint, icon);
    }

    public Namespace id() {
        return id;
    }

    public Component displayName() {
        return displayName;
    }

    /**
     * Optional localized description of how this in-world interaction is performed
     * (for example, "Use an axe on logs in-world").
     */
    public Optional<Component> interactionHint() {
        return Optional.ofNullable(interactionHint);
    }

    /**
     * Returns a defensive copy of the visual icon stack (or {@link ItemStack#EMPTY} if none).
     */
    public ItemStack icon() {
        return icon.isEmpty() ? ItemStack.EMPTY : icon.copy();
    }

    /**
     * Returns the visual icon wrapped as a normalized {@link ContentStack} for UI rendering.
     */
    public Optional<ContentStack<Item, ItemStack>> iconStack() {
        if (icon.isEmpty()) {
            return Optional.empty();
        }
        ContentStack<Item, ItemStack> stack = ContentStack.fromStack(icon.copy()).normalize();
        return stack.isEmpty() ? Optional.empty() : Optional.of(stack);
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
    public Optional<ComponentStackKey> contentKey() {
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
