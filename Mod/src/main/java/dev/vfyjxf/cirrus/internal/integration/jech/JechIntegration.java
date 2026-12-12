package dev.vfyjxf.cirrus.internal.integration.jech;

import dev.vfyjxf.cirrus.api.search.SearchTexts;
import net.neoforged.fml.ModList;

/**
 * Optional Just Enough Characters integration entry point.
 *
 * <p>Holds no JECh types in its signature so callers can safely reference it
 * when {@code jecharacters} is not installed. Installing a {@link SearchTexts.TextMatcher}
 * disables substring-only fast paths in {@code RecipeDatabaseSearchEngine} so
 * phonetic queries and live JECh config hot-reloads take effect immediately.
 */
public final class JechIntegration {

    public static final String modId = "jecharacters";

    private JechIntegration() {
        throw new AssertionError("This class should not be instantiated!");
    }

    public static boolean isLoaded() {
        ModList modList = ModList.get();
        return modList != null && modList.isLoaded(modId);
    }

    /**
     * Installs the JECh phonetic matcher into {@link SearchTexts} when JECh is
     * loaded and no custom matcher has already been registered.
     */
    public static boolean install() {
        if (!isLoaded() || SearchTexts.matcher() != null) {
            return false;
        }
        JechSearchBridge.install();
        return true;
    }
}
