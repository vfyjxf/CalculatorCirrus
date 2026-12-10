package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.Objects;

/**
 * Visual grouping and ordering identity for content entries in UI layouts.
 *
 * @param id          stable group identifier
 * @param label       localized display label
 * @param accentColor ARGB accent color used for section badges/fallbacks
 * @param sortOrder   deterministic layout ordering weight (lower appears earlier)
 */
public record PresentationGroup(Namespace id, Component label, int accentColor, int sortOrder) {

    public PresentationGroup {
        id = id == null ? CirrusNamespaces.ofInternal("unknown") : id;
        label = label == null ? Component.literal(id.path()) : label;
    }

    public String name() {
        return id.path().toUpperCase(Locale.ROOT);
    }

    public String displayText() {
        return label.getString();
    }

    public boolean is(Namespace otherId) {
        return Objects.equals(this.id, otherId);
    }
}
