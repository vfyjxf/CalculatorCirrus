package dev.vfyjxf.cirrus.api.register;

import dev.vfyjxf.cirrus.api.ui.card.CardBodyLayoutProvider;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionContributor;
import dev.vfyjxf.cirrus.api.ui.card.CardMacroRenderer;
import dev.vfyjxf.cirrus.api.ui.card.CardSpineContributor;
import dev.vfyjxf.cirrus.api.ui.card.StepCardPredicate;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jetbrains.annotations.ApiStatus;

/**
 * External Growing API registration surface exposed via
 * {@link dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin#registerStepCard}.
 *
 * <p>Higher {@code priority} values take precedence for single-winner providers (body layouts and
 * macro renderers) and appear earlier for additive contributors (extension tiles and spine badges).
 */
@ApiStatus.NonExtendable
public interface StepCardRegister {

    void registerExtension(
        Namespace id,
        int priority,
        StepCardPredicate filter,
        CardExtensionContributor contributor
    );

    default void registerExtension(Namespace id, StepCardPredicate filter, CardExtensionContributor contributor) {
        registerExtension(id, 0, filter, contributor);
    }

    void registerBodyLayout(
        Namespace id,
        int priority,
        StepCardPredicate filter,
        CardBodyLayoutProvider provider
    );

    default void registerBodyLayout(Namespace id, StepCardPredicate filter, CardBodyLayoutProvider provider) {
        registerBodyLayout(id, 0, filter, provider);
    }

    void registerMacroRenderer(
        Namespace id,
        int priority,
        StepCardPredicate filter,
        CardMacroRenderer renderer
    );

    void registerSpineContributor(
        Namespace id,
        int priority,
        StepCardPredicate filter,
        CardSpineContributor contributor
    );
}
