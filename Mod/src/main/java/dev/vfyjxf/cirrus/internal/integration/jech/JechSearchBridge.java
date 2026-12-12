package dev.vfyjxf.cirrus.internal.integration.jech;

import dev.vfyjxf.cirrus.api.search.SearchTexts;
import me.towdium.jecharacters.utils.Match;

/**
 * Isolated classloading bridge referencing JECh's {@link Match}.
 * Only loaded after {@link JechIntegration#isLoaded()} confirms JECh is present.
 */
final class JechSearchBridge {

    private static final SearchTexts.TextMatcher matcher = Match::contains;

    private JechSearchBridge() {
        throw new AssertionError("This class should not be instantiated!");
    }

    static SearchTexts.TextMatcher matcher() {
        return matcher;
    }

    static void install() {
        SearchTexts.setMatcher(matcher);
    }
}
