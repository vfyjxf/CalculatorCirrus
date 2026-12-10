package dev.vfyjxf.cirrus.ui.execution.overlay;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class ExecutionOverlayOpenState {
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static volatile boolean open = false;
    private static volatile long dismissedPlanVersion = Long.MIN_VALUE;

    private ExecutionOverlayOpenState() {}

    public static boolean open() {
        return open;
    }

    public static boolean setOpen(boolean nextOpen) {
        if (nextOpen) {
            dismissedPlanVersion = Long.MIN_VALUE;
        }
        if (open == nextOpen) {
            return open;
        }
        open = nextOpen;
        notifyListeners();
        return open;
    }

    /**
     * Marks the overlay closed for {@code activePlanVersion} so context-aware auto-peek does not immediately
     * re-open it on the next container until a new plan starts or the user manually opens it.
     */
    public static boolean setOpen(boolean nextOpen, long activePlanVersion) {
        if (!nextOpen) {
            dismissedPlanVersion = activePlanVersion;
        } else {
            dismissedPlanVersion = Long.MIN_VALUE;
        }
        return setOpen(nextOpen);
    }

    public static boolean toggle() {
        return setOpen(!open);
    }

    public static boolean toggle(long activePlanVersion) {
        return setOpen(!open, activePlanVersion);
    }

    /**
     * Synchronizes overlay open state when a compatible container screen opens:
     * keeps the overlay closed when there is no active execution plan (so JEI's area stays free),
     * and auto-peeks it open when an active plan exists and was not dismissed for this version.
     */
    public static boolean syncForScreenOpen(boolean autoPeekEnabled, boolean hasActivePlan, long activePlanVersion) {
        if (!hasActivePlan) {
            setOpen(false);
            return false;
        }
        return autoPeekIfEligible(autoPeekEnabled, true, activePlanVersion);
    }

    /**
     * Context-aware Auto-Peek (Scheme A): opens the execution overlay automatically when a matching container
     * screen opens with an active plan, unless the user explicitly dismissed this plan version.
     */
    public static boolean autoPeekIfEligible(boolean autoPeekEnabled, boolean hasActivePlan, long activePlanVersion) {
        if (!autoPeekEnabled || !hasActivePlan || open) {
            return false;
        }
        if (dismissedPlanVersion == activePlanVersion) {
            return false;
        }
        setOpen(true);
        return true;
    }

    public static void resetDismissedState() {
        dismissedPlanVersion = Long.MIN_VALUE;
    }

    public static void addListener(Runnable listener) {
        if (listener == null || listeners.contains(listener)) {
            return;
        }
        listeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        if (listener == null) {
            return;
        }
        listeners.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
