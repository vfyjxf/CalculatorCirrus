package dev.vfyjxf.cirrus.internal.integration.jei;

import mezz.jei.api.helpers.IGuiHelper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanFlowRecipeCategoryScaleTest {

    @Test
    void usesStableCompactScaleAcrossGuiScales() {
        float scale = PlanFlowRecipeCategory.resolvedCategoryScale();
        assertEquals(PlanFlowRecipeCategory.compactCategoryScale, scale, 1e-4f);
        int requestedW = Math.round(PlanFlowRecipeCategory.width * scale);
        int requestedH = Math.round(PlanFlowRecipeCategory.height * scale);
        assertTrue(requestedW <= 212, "Compact width should stay <= 212px: " + requestedW);
        assertTrue(requestedH + 64 < 266, "Compact height + JEI header/footer must fit 266px viewport: " + requestedH);
    }

    @Test
    void disablesJeiRecipeBorderBecauseCategoryDrawsOwnOreUiFrame() {
        IGuiHelper guiHelper = (IGuiHelper) Proxy.newProxyInstance(
            IGuiHelper.class.getClassLoader(),
            new Class<?>[]{IGuiHelper.class},
            (proxy, method, args) -> null
        );
        PlanFlowRecipeCategory category = new PlanFlowRecipeCategory(guiHelper);
        assertFalse(category.needsRecipeBorder());
    }
}
