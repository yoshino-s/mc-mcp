package dev.mcmcp.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {
    @Accessor("xpos")
    void mcmcp$setXpos(double xpos);

    @Accessor("ypos")
    void mcmcp$setYpos(double ypos);
}
