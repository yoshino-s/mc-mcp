package dev.mcmcp.core.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.concurrent.Callable;

/**
 * Abstraction over Minecraft + Mod Loader (Fabric, Forge, NeoForge; MC 1.20.x & 1.21.x).
 * All Minecraft-specific operations execute safely on the appropriate game thread.
 */
public interface GameBridge {

    record ModInfo(String id, String name, String version) {}

    record ScreenshotData(byte[] pngBytes, int width, int height, int originalWidth, int originalHeight, String savedPath) {}

    // --- Environment & Mod Discovery ---
    String getLoaderName();
    String getMinecraftVersion();
    String getModVersion();
    boolean isClient();
    boolean isInWorld();
    boolean isModLoaded(String modId);
    List<ModInfo> getLoadedMods();

    // --- Thread Dispatch ---
    <T> T runOnMainThread(Callable<T> task) throws Exception;
    <T> T runOnServerThread(Callable<T> task) throws Exception;
    boolean hasIntegratedOrDedicatedServer();

    // --- Native Object Accessors (for conditional mod integrations) ---
    Object getClientPlayerObject();
    Object getServerPlayerObject();
    Object getClientLevelObject();
    Object getServerLevelObject();
    Object getCurrentScreenObject();
    Object getCurrentMenuObject();
    Object getBlockEntityObject(int x, int y, int z, boolean preferServer);
    Object getBlockPosObject(int x, int y, int z);
    int[] getPlayerBlockCoords();
    int[] getTargetedBlockCoords(double maxDistance);
    JsonObject serializeItemStackObject(Object itemStack);
    String extractTextFromComponent(Object component);
    Object resolveItemStackById(String itemId, int count);

    // --- Screenshot ---
    ScreenshotData takeScreenshot(int maxWidth, int maxHeight, String savePath) throws Exception;

    default ScreenshotData takeScreenshot(int maxWidth, int maxHeight, String savePath, boolean cropToGui) throws Exception {
        return takeScreenshot(maxWidth, maxHeight, savePath);
    }

    // --- World, Block, Item, Player, Entities, Machines ---
    JsonObject getWorldInfo() throws Exception;
    JsonObject getBlockInfo(Integer x, Integer y, Integer z, boolean useTargeted, boolean includeNbt) throws Exception;
    default JsonObject inspectMachine(Integer x, Integer y, Integer z, String side, boolean fromOpenUi) throws Exception {
        return getBlockInfo(x, y, z, x == null || y == null || z == null, true);
    }
    JsonObject scanBlocks(Integer centerX, Integer centerY, Integer centerZ, int radius, String filter, int maxResults) throws Exception;
    JsonObject getInventory(boolean includeTooltips, boolean includeContainer) throws Exception;
    JsonObject getItemInfo(String slot, String itemId, boolean includeTooltips, boolean includeNbt) throws Exception;
    JsonObject searchItems(String query, String modId, String tag, int limit, int offset) throws Exception;
    JsonObject getPlayerInfo(double raycastDistance) throws Exception;
    JsonObject getNearbyEntities(double radius, String typeFilter, int limit) throws Exception;

    // --- Gameplay Actions ---
    JsonObject executeCommand(String command) throws Exception;
    JsonObject sendChat(String message) throws Exception;
    JsonObject playerLook(Double yaw, Double pitch, Double targetX, Double targetY, Double targetZ) throws Exception;
    JsonObject playerMove(boolean forward, boolean backward, boolean left, boolean right, boolean jump, boolean sneak, boolean sprint, int durationTicks) throws Exception;
    JsonObject selectHotbar(int slot) throws Exception;
    JsonObject interactBlock(int x, int y, int z, String face, String hand, boolean lookAt) throws Exception;
    JsonObject interactEntity(int entityId, String hand) throws Exception;
    JsonObject useItem(String hand) throws Exception;
    JsonObject attack(Integer entityId) throws Exception;
    JsonObject dropItem(boolean all) throws Exception;

    // --- UI Info & UI Manipulation ---
    JsonObject getUiInfo(boolean includeEmptySlots) throws Exception;
    JsonObject uiClick(Double x, Double y, Integer widgetIndex, String widgetText, int button, boolean doubleClick) throws Exception;
    default JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText, int button, boolean doubleClick) throws Exception {
        return uiClick(x, y, widgetIndex, widgetText, button, doubleClick);
    }
    default JsonObject uiHover(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText) throws Exception {
        throw new UnsupportedOperationException("uiHover not implemented");
    }
    default JsonObject uiDrag(Double fromX, Double fromY, Double toX, Double toY,
                              Integer fromSlot, Integer toSlot, int button, int steps) throws Exception {
        throw new UnsupportedOperationException("uiDrag not implemented");
    }
    JsonObject uiClickSlot(int slotIndex, String clickType, int button) throws Exception;
    JsonObject uiTypeText(String text, Integer widgetIndex, boolean clearFirst, boolean submit) throws Exception;
    JsonObject uiKeyPress(String key, Integer keyCode, boolean shift, boolean ctrl, boolean alt) throws Exception;
    JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY) throws Exception;
    JsonObject uiClose() throws Exception;

    default JsonArray getLoadedModsJson(String filter) {
        JsonArray arr = new JsonArray();
        String lc = filter != null ? filter.toLowerCase() : null;
        for (ModInfo m : getLoadedMods()) {
            if (lc != null && !lc.isEmpty()) {
                boolean match = m.id().toLowerCase().contains(lc) || m.name().toLowerCase().contains(lc);
                if (!match) continue;
            }
            JsonObject obj = new JsonObject();
            obj.addProperty("id", m.id());
            obj.addProperty("name", m.name());
            obj.addProperty("version", m.version());
            arr.add(obj);
        }
        return arr;
    }
}
