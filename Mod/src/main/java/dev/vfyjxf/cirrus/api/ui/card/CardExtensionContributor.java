package dev.vfyjxf.cirrus.api.ui.card;

import java.util.List;

/**
 * Contributes one or more {@link CardExtensionTile}s to matching step cards and inspector views.
 */
@FunctionalInterface
public interface CardExtensionContributor {

    void contribute(StepCardContext context, List<CardExtensionTile> out);
}
