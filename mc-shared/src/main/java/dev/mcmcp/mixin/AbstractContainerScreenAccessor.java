package dev.mcmcp.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface AbstractContainerScreenAccessor {
    @Accessor("leftPos")
    int mcmcp$getLeftPos();

    @Accessor("topPos")
    int mcmcp$getTopPos();

    @Accessor("imageWidth")
    int mcmcp$getImageWidth();

    @Accessor("imageHeight")
    int mcmcp$getImageHeight();

    @Accessor("hoveredSlot")
    Slot mcmcp$getHoveredSlot();
}
