package dev.vfyjxf.cirrus.api.ui.card;

import java.util.List;

/**
 * Contributes compact micro-emblems into the left Swiss machine spine of matching step cards.
 */
@FunctionalInterface
public interface CardSpineContributor {

    void contribute(StepCardContext context, List<CardSpineBadge> out);
}
