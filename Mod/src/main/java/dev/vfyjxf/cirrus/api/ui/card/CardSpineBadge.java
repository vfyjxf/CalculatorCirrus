package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;

import java.util.Objects;

/**
 * Compact micro-emblem tucked inside the left Swiss machine spine (e.g. AUTO, LOCK, tier code).
 */
public record CardSpineBadge(
    Namespace id,
    String compactText,
    Component tooltip,
    int accentColor
) {
    public CardSpineBadge {
        Objects.requireNonNull(id, "id");
        compactText = compactText == null ? "" : compactText;
        tooltip = tooltip == null ? Component.literal(compactText) : tooltip;
    }
}
