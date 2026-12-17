package dev.mcmcp.mc121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.mc.McVersionShim;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;

/**
 * Minecraft 1.21.x shim. Contains zero references to client-only classes so it loads safely on Dedicated Servers.
 */
public final class Mc121Shim implements McVersionShim {
    @Override
    public String getMinecraftVersion() {
        try {
            return SharedConstants.getCurrentVersion().getName();
        } catch (Throwable t) {
            return "1.21.x";
        }
    }

    @Override
    public String serializeBlockEntityNbt(BlockEntity blockEntity, Level level) {
        if (blockEntity == null || level == null) return null;
        try {
            CompoundTag tag = blockEntity.saveWithFullMetadata(level.registryAccess());
            return tag != null ? tag.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void fillItemExtraInfo(ItemStack stack, Player player, Level level, boolean includeTooltips, boolean includeNbt, JsonObject out) {
        if (includeTooltips) {
            try {
                Item.TooltipContext ctx = level != null ? Item.TooltipContext.of(level) : Item.TooltipContext.EMPTY;
                List<Component> lines = stack.getTooltipLines(ctx, player, TooltipFlag.Default.NORMAL);
                JsonArray tips = new JsonArray();
                for (Component c : lines) {
                    tips.add(c.getString());
                }
                out.add("tooltips", tips);
            } catch (Throwable ignored) {
            }
        }
        if (includeNbt) {
            try {
                if (level != null) {
                    Tag saved = stack.saveOptional(level.registryAccess());
                    out.addProperty("nbt", saved.toString());
                }
                if (!stack.getComponentsPatch().isEmpty()) {
                    out.addProperty("components_patch", stack.getComponentsPatch().toString());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY) {
        return Mc121ClientShim.dispatchMouseScrolled(screenObj, mouseX, mouseY, deltaX, deltaY);
    }

    @Override
    public String getStatusEffectId(MobEffectInstance effect) {
        if (effect == null || effect.getEffect() == null) return "unknown";
        return effect.getEffect().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
    }

    @Override
    public String getStatusEffectName(MobEffectInstance effect) {
        if (effect == null || effect.getEffect() == null) return "unknown";
        return effect.getEffect().value().getDisplayName().getString();
    }

    @Override
    public int[] getContainerScreenBounds(Object containerScreenObj) {
        return Mc121ClientShim.getContainerScreenBounds(containerScreenObj);
    }

    @Override
    public Slot getHoveredSlot(Object containerScreenObj) {
        return Mc121ClientShim.getHoveredSlot(containerScreenObj);
    }

    @Override
    public CommandExecResult executeServerCommand(MinecraftServer server, CommandSourceStack source, String command) {
        final boolean[] callbackFired = {false};
        final boolean[] succeeded = {false};
        final int[] resultVal = {0};
        CommandSourceStack wrapped = source.withCallback((success, result) -> {
            callbackFired[0] = true;
            succeeded[0] = success;
            resultVal[0] = result;
        });
        try {
            server.getCommands().performPrefixedCommand(wrapped, command);
            return new CommandExecResult(callbackFired[0] && succeeded[0], resultVal[0], null);
        } catch (Throwable t) {
            return new CommandExecResult(false, 0, t.getMessage());
        }
    }
}
