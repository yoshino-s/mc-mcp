package dev.mcmcp.mc;

import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Tiny shim isolating the few API differences between Minecraft 1.20.x and Minecraft 1.21.x.
 * Uses Object for client-only Screen parameters so the interface is 100% Dedicated-Server safe.
 */
public interface McVersionShim {
    record CommandExecResult(boolean success, int returnValue, String error) {}

    String getMinecraftVersion();

    String serializeBlockEntityNbt(BlockEntity blockEntity, Level level);

    void fillItemExtraInfo(ItemStack stack, Player player, Level level, boolean includeTooltips, boolean includeNbt, JsonObject out);

    boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY);

    String getStatusEffectId(MobEffectInstance effect);

    String getStatusEffectName(MobEffectInstance effect);

    /**
     * Returns [leftPos, topPos, imageWidth, imageHeight] for an AbstractContainerScreen.
     */
    int[] getContainerScreenBounds(Object containerScreenObj);

    Slot getHoveredSlot(Object containerScreenObj);

    CommandExecResult executeServerCommand(MinecraftServer server, CommandSourceStack source, String command);
}
