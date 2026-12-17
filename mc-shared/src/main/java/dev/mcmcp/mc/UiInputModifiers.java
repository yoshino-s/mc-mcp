package dev.mcmcp.mc;

import java.util.function.Supplier;

/**
 * Client-thread modifier key override (Shift / Ctrl / Alt) hooked by {@link dev.mcmcp.mixin.ScreenModifierMixin}
 * so {@code Screen.hasShiftDown()}, {@code hasControlDown()}, and {@code hasAltDown()} report active
 * during synthetic UI clicks/drags/key events across all vanilla and modded GUI frameworks.
 */
public final class UiInputModifiers {
    private static volatile boolean shift;
    private static volatile boolean ctrl;
    private static volatile boolean alt;

    private UiInputModifiers() {}

    public static boolean isShift() {
        return shift;
    }

    public static boolean isCtrl() {
        return ctrl;
    }

    public static boolean isAlt() {
        return alt;
    }

    public static <T> T withModifiers(boolean useShift, boolean useCtrl, boolean useAlt, Supplier<T> action) {
        boolean prevShift = shift;
        boolean prevCtrl = ctrl;
        boolean prevAlt = alt;
        shift = prevShift || useShift;
        ctrl = prevCtrl || useCtrl;
        alt = prevAlt || useAlt;
        try {
            return action.get();
        } finally {
            shift = prevShift;
            ctrl = prevCtrl;
            alt = prevAlt;
        }
    }
}
