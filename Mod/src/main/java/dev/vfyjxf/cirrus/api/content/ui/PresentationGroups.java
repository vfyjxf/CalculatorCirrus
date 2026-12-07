package dev.vfyjxf.cirrus.api.content.ui;

import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;

/**
 * Builtin {@link PresentationGroup} constants and canonical sort-order bands.
 * Third-party extensions may choose any {@code sortOrder} to interleave cleanly between bands.
 */
public final class PresentationGroups {

    public static final int itemOrder = 100;
    public static final int fluidOrder = 200;
    public static final int extensionDefaultOrder = 300;
    public static final int mixedOrder = 350;
    public static final int catalystOrder = 400;
    public static final int valueOrder = 500;
    public static final int unknownOrder = 900;

    public static final Namespace itemId = CirrusNamespaces.ofInternal("item");
    public static final Namespace fluidId = CirrusNamespaces.ofInternal("fluid");
    public static final Namespace mixedId = CirrusNamespaces.ofInternal("mixed");
    public static final Namespace catalystId = CirrusNamespaces.ofInternal("catalyst");
    public static final Namespace valueId = CirrusNamespaces.ofInternal("value");
    public static final Namespace unknownId = CirrusNamespaces.ofInternal("unknown");

    public static final PresentationGroup item = new PresentationGroup(
        itemId,
        Component.translatable("cirrus.ui.content.cat_item"),
        0xFFA8BAD8,
        itemOrder
    );
    public static final PresentationGroup fluid = new PresentationGroup(
        fluidId,
        Component.translatable("cirrus.ui.content.cat_fluid"),
        0xFF8EC3DC,
        fluidOrder
    );
    public static final PresentationGroup mixed = new PresentationGroup(
        mixedId,
        Component.translatable("cirrus.ui.content.cat_mixed"),
        0xFF9AC8C2,
        mixedOrder
    );
    public static final PresentationGroup catalyst = new PresentationGroup(
        catalystId,
        Component.translatable("cirrus.ui.content.cat_catalyst"),
        0xFFC1B3E8,
        catalystOrder
    );
    public static final PresentationGroup value = new PresentationGroup(
        valueId,
        Component.translatable("cirrus.ui.content.cat_value"),
        0xFFB4A3E8,
        valueOrder
    );
    public static final PresentationGroup unknown = new PresentationGroup(
        unknownId,
        Component.translatable("cirrus.ui.content.cat_unknown"),
        0xFF9EA7AF,
        unknownOrder
    );

    private PresentationGroups() {}
}
