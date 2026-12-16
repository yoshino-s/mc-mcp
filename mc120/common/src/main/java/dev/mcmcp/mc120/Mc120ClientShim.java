package dev.mcmcp.mc120;

import dev.mcmcp.mixin.AbstractContainerScreenAccessor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.Slot;

/**
 * Client-only 1.20.x shim helpers. Only class-loaded on client environments.
 */
final class Mc120ClientShim {
    private Mc120ClientShim() {}

    static boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY) {
        if (screenObj instanceof Screen screen) {
            return screen.mouseScrolled(mouseX, mouseY, deltaY);
        }
        return false;
    }

    static int[] getContainerScreenBounds(Object containerScreenObj) {
        if (containerScreenObj instanceof AbstractContainerScreenAccessor acc) {
            return new int[]{
                    acc.mcmcp$getLeftPos(),
                    acc.mcmcp$getTopPos(),
                    acc.mcmcp$getImageWidth(),
                    acc.mcmcp$getImageHeight()
            };
        }
        return new int[]{0, 0, 176, 166};
    }

    static Slot getHoveredSlot(Object containerScreenObj) {
        if (containerScreenObj instanceof AbstractContainerScreenAccessor acc) {
            return acc.mcmcp$getHoveredSlot();
        }
        return null;
    }
}
