package dev.mcmcp.mc;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.BlockHitResult;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

/**
 * Version shim isolating Minecraft API differences across 1.18.x, 1.19.x, 1.20.x, and 1.21.x.
 * Uses Object for client-only parameters so the interface is 100% Dedicated-Server safe.
 */
public interface McVersionShim extends RecipeShim {
    record CommandExecResult(boolean success, int returnValue, String error) {}

    record LocatedTarget(String id, BlockPos pos) {}

    String getMinecraftVersion();

    // --- Registry & Resource Identifiers ---

    String getBlockId(Block block);

    String getItemId(Item item);

    String getFluidId(Fluid fluid);

    String getEntityTypeId(EntityType<?> type);

    String getBlockEntityTypeId(BlockEntityType<?> type);

    String getTagId(TagKey<?> tag);

    String getResourceKeyId(ResourceKey<?> key);

    Optional<Item> findItem(String itemId);

    void forEachItem(BiConsumer<String, Item> consumer);

    String getDimensionId(Level level);

    ServerLevel findDimension(MinecraftServer server, String dimensionQuery);

    boolean isResourceId(Object obj);

    boolean isResourceIdClass(Class<?> cls);

    // --- World / Level / Entity / Inventory ---

    int getMinBuildHeight(Level level);

    int getMaxBuildHeight(Level level);

    BlockPos getSharedSpawnPos(Level level);

    boolean isDay(Level level);

    void fillDimensionTypeAttributes(Level level, JsonObject out);

    boolean isBlockReplaceable(BlockState state);

    ServerLevel getServerPlayerLevel(ServerPlayer player);

    Level getEntityLevel(Entity entity);

    boolean isEntityOnGround(Entity entity);

    int getSelectedHotbarSlot(Inventory inv);

    void setSelectedHotbarSlot(Inventory inv, int slot);

    boolean interactionConsumesAction(InteractionResult res);

    boolean interactionShouldSwing(InteractionResult res);

    String interactionResultName(InteractionResult res);

    // --- Biomes & Structures ---

    List<String> listMatchingBiomes(Level level, String query);

    LocatedTarget locateBiome(ServerLevel level, String query, BlockPos origin,
                              int radius, int horizontalStep, int verticalStep,
                              List<String> matchedIdsOut);

    List<String> listMatchingStructures(Level level, String query);

    LocatedTarget locateStructure(ServerLevel level, String query, BlockPos origin,
                                  int radiusChunks, boolean skipExplored,
                                  List<String> matchedIdsOut);

    // --- BlockEntity, Items, Effects & NBT ---

    String serializeBlockEntityNbt(BlockEntity blockEntity, Level level);

    void fillItemExtraInfo(ItemStack stack, Player player, Level level, boolean includeTooltips, boolean includeNbt, JsonObject out);

    String getStatusEffectId(MobEffectInstance effect);

    String getStatusEffectName(MobEffectInstance effect);

    double getNumericTagDouble(NumericTag tag);

    long getNumericTagLong(NumericTag tag);

    String getStringTagValue(StringTag tag);

    Set<String> getCompoundTagKeys(CompoundTag tag);

    String getTagAsString(Tag tag);

    // --- Server Command Execution ---

    CommandExecResult executeServerCommand(MinecraftServer server,
                                           ServerPlayer playerOrNull,
                                           ServerLevel targetLevelOrNull,
                                           Double x, Double y, Double z,
                                           String command,
                                           List<String> outputLines,
                                           String[] outDimension);

    // --- Client-Only Operations (Object params for Dedicated-Server safety) ---

    CompletableFuture<GameBridge.ScreenshotData> captureScreenshotAsync(int maxWidth, int maxHeight, String savePath, boolean cropToGui);

    void sendClientCommand(Object localPlayerObj, String cmd);

    void sendClientChat(Object localPlayerObj, String message);

    void sendSneakPacket(Object localPlayerObj, boolean sneaking);

    InteractionResult useItemOn(Object gameModeObj, Object localPlayerObj, Object clientLevelObj, InteractionHand hand, BlockHitResult hit);

    InteractionResult useItem(Object gameModeObj, Object localPlayerObj, Object clientLevelObj, InteractionHand hand);

    /**
     * Returns [leftPos, topPos, imageWidth, imageHeight] for an AbstractContainerScreen.
     */
    int[] getContainerScreenBounds(Object containerScreenObj);

    Slot getHoveredSlot(Object containerScreenObj);

    int getWidgetX(Object abstractWidgetObj);

    int getWidgetY(Object abstractWidgetObj);

    void setWidgetFocused(Object widgetObj, boolean focused);

    /**
     * Returns [x, y, width, height] for a GuiEventListener if available (ScreenRectangle in 1.19.4+), or null.
     */
    int[] getListenerBounds(Object listenerObj);

    boolean dispatchMouseClicked(Object guiListenerObj, double mouseX, double mouseY, int button);

    boolean dispatchMouseReleased(Object guiListenerObj, double mouseX, double mouseY, int button);

    boolean dispatchMouseDragged(Object guiListenerObj, double mouseX, double mouseY, int button, double dragX, double dragY);

    boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY);

    boolean dispatchKeyPressed(Object guiListenerObj, int keyCode, int scanCode, int modifiers);

    boolean dispatchKeyReleased(Object guiListenerObj, int keyCode, int scanCode, int modifiers);

    boolean dispatchCharTyped(Object guiListenerObj, char ch, int modifiers);
}
