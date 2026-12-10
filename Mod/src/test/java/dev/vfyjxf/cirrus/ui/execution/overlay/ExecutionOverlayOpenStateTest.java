package dev.vfyjxf.cirrus.ui.execution.overlay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionOverlayOpenStateTest {

    @Test
    void stateChangesNotifyRegisteredListeners() {
        ExecutionOverlayOpenState.setOpen(true);
        int[] calls = {0};
        Runnable listener = () -> calls[0]++;
        ExecutionOverlayOpenState.addListener(listener);
        try {
            assertFalse(ExecutionOverlayOpenState.setOpen(false));
            assertEquals(1, calls[0]);

            assertFalse(ExecutionOverlayOpenState.setOpen(false));
            assertEquals(1, calls[0]);

            assertTrue(ExecutionOverlayOpenState.toggle());
            assertEquals(2, calls[0]);

            ExecutionOverlayOpenState.removeListener(listener);
            ExecutionOverlayOpenState.setOpen(false);
            assertEquals(2, calls[0]);
        } finally {
            ExecutionOverlayOpenState.removeListener(listener);
            ExecutionOverlayOpenState.resetDismissedState();
            ExecutionOverlayOpenState.setOpen(false);
        }
    }

    @Test
    void syncForScreenOpenKeepsOverlayClosedWithoutActivePlanAndPeeksWhenPlanStarts() {
        try {
            // Even if previously open, opening a container with no active plan closes it so JEI area stays free.
            ExecutionOverlayOpenState.setOpen(true);
            assertFalse(ExecutionOverlayOpenState.syncForScreenOpen(true, false, 0L));
            assertFalse(ExecutionOverlayOpenState.open());

            // Starting a plan auto-peeks when a matching container opens.
            assertTrue(ExecutionOverlayOpenState.syncForScreenOpen(true, true, 10L));
            assertTrue(ExecutionOverlayOpenState.open());

            // Dismissing this plan version prevents immediate re-peek until a new plan starts.
            ExecutionOverlayOpenState.setOpen(false, 10L);
            assertFalse(ExecutionOverlayOpenState.syncForScreenOpen(true, true, 10L));
            assertFalse(ExecutionOverlayOpenState.open());

            // A newer plan version auto-peeks again.
            assertTrue(ExecutionOverlayOpenState.syncForScreenOpen(true, true, 11L));
            assertTrue(ExecutionOverlayOpenState.open());
        } finally {
            ExecutionOverlayOpenState.resetDismissedState();
            ExecutionOverlayOpenState.setOpen(false);
        }
    }
}
