package dev.mcmcp.core.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.recipe.RecipeQuery;

import java.nio.file.Path;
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
    default Path getConfigDir() { return null; }
    default Path getServerConfigDir() { return null; }

    // --- Thread Dispatch ---
    <T> T runOnMainThread(Callable<T> task) throws Exception;
    <T> T runOnServerThread(Callable<T> task) throws Exception;
    boolean hasIntegratedOrDedicatedServer();

    // --- Native Object Accessors (for conditional mod integrations) ---
    default Object getServerObject() { return null; }
    default void onServerStopping(Runnable listener) {}
    default int getServerTickCount() { return 0; }
    default Object getProfilerCommandSource() { return null; }

    /** Immutable capture of an Observable or Carpet key, with no references to the live world. */
    record ProfilePosition(int x, int y, int z) {}
    record ProfileTarget(String kind, String name, String dimension, Integer entityId, ProfilePosition position) {}
    default ProfileTarget describeProfileTarget(Object target, Object dimension, String name) { return null; }
    Object getClientPlayerObject();
    Object getServerPlayerObject();
    Object getClientLevelObject();
    Object getServerLevelObject();
    Object getCurrentScreenObject();
    Object getCurrentMenuObject();
    Object getBlockEntityObject(int x, int y, int z, boolean preferServer);
    default String getLoadedBlockEntityClass(int x, int y, int z, boolean server) { return null; }
    default String getItemClass(String itemId) { return null; }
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

    // --- World, Dimensions, Biomes, Structures, Block, Item, Player, Entities, Machines ---
    JsonObject getWorldInfo() throws Exception;
    default JsonObject listDimensions(String filter) throws Exception {
        throw new UnsupportedOperationException("listDimensions not implemented");
    }
    default JsonObject locateBiome(String biome, String dimension, Integer x, Integer y, Integer z,
                                   int radius, int horizontalStep, int verticalStep, boolean listOnly) throws Exception {
        throw new UnsupportedOperationException("locateBiome not implemented");
    }
    default JsonObject locateStructure(String structure, String dimension, Integer x, Integer y, Integer z,
                                       int radiusChunks, boolean skipExplored, boolean listOnly) throws Exception {
        throw new UnsupportedOperationException("locateStructure not implemented");
    }
    JsonObject getBlockInfo(Integer x, Integer y, Integer z, boolean useTargeted, boolean includeNbt) throws Exception;
    default JsonObject inspectMachine(Integer x, Integer y, Integer z, String side, boolean fromOpenUi) throws Exception {
        return getBlockInfo(x, y, z, x == null || y == null || z == null, true);
    }
    JsonObject scanBlocks(Integer centerX, Integer centerY, Integer centerZ, int radius, String filter, int maxResults) throws Exception;
    JsonObject getInventory(boolean includeTooltips, boolean includeContainer) throws Exception;
    JsonObject getItemInfo(String slot, String itemId, boolean includeTooltips, boolean includeNbt) throws Exception;
    JsonObject searchItems(String query, String modId, String tag, int limit, int offset) throws Exception;
    default JsonObject queryRecipes(RecipeQuery query) throws Exception {
        throw new UnsupportedOperationException("Recipe lookup is unavailable on this bridge.");
    }
    JsonObject getPlayerInfo(double raycastDistance) throws Exception;
    JsonObject getNearbyEntities(double radius, String typeFilter, int limit) throws Exception;

    // --- Gameplay Actions ---
    JsonObject executeCommand(String command) throws Exception;
    default JsonObject executeCommand(String command, String dimension, Double x, Double y, Double z,
                                      boolean asClient, boolean asConsole) throws Exception {
        return executeCommand(command);
    }
    JsonObject sendChat(String message) throws Exception;
    JsonObject playerLook(Double yaw, Double pitch, Double targetX, Double targetY, Double targetZ) throws Exception;
    default JsonObject playerLook(Double yaw, Double pitch, Double deltaYaw, Double deltaPitch,
                                  Double targetX, Double targetY, Double targetZ, Integer entityId) throws Exception {
        return playerLook(yaw, pitch, targetX, targetY, targetZ);
    }
    JsonObject playerMove(boolean forward, boolean backward, boolean left, boolean right, boolean jump, boolean sneak, boolean sprint, int durationTicks) throws Exception;
    JsonObject selectHotbar(int slot) throws Exception;
    JsonObject interactBlock(int x, int y, int z, String face, String hand, boolean lookAt) throws Exception;
    default JsonObject interactBlock(Integer x, Integer y, Integer z, String face, String hand, boolean lookAt, boolean sneak) throws Exception {
        if (x == null || y == null || z == null) {
            throw new IllegalArgumentException("Coordinates (x, y, z) are required.");
        }
        return interactBlock(x, y, z, face, hand, lookAt);
    }
    default JsonObject clickBlock(Integer x, Integer y, Integer z, String button, String face, String hand,
                                  boolean sneak, boolean lookAt, int holdTicks) throws Exception {
        if ("left".equalsIgnoreCase(button)) {
            return attack(null, x, y, z, face, sneak, lookAt);
        }
        return interactBlock(x, y, z, face, hand, lookAt, sneak);
    }
    JsonObject interactEntity(int entityId, String hand) throws Exception;
    default JsonObject interactEntity(int entityId, String hand, boolean sneak, boolean lookAt) throws Exception {
        return interactEntity(entityId, hand);
    }
    JsonObject useItem(String hand) throws Exception;
    default JsonObject useItem(String hand, String button, boolean sneak, String targetType,
                               Integer x, Integer y, Integer z, String face, Integer entityId,
                               boolean lookAt, int holdTicks) throws Exception {
        return useItem(hand);
    }
    JsonObject attack(Integer entityId) throws Exception;
    default JsonObject attack(Integer entityId, Integer x, Integer y, Integer z, String face,
                              boolean sneak, boolean lookAt) throws Exception {
        return attack(entityId);
    }
    JsonObject dropItem(boolean all) throws Exception;
    default JsonObject openUi(String type, Integer x, Integer y, Integer z, Integer entityId,
                              String face, String hand, boolean sneak) throws Exception {
        if (x != null && y != null && z != null) {
            return interactBlock(x, y, z, face, hand, true, sneak);
        }
        throw new UnsupportedOperationException("openUi not implemented");
    }

    // --- UI Info & UI Manipulation ---
    JsonObject getUiInfo(boolean includeEmptySlots) throws Exception;
    JsonObject uiClick(Double x, Double y, Integer widgetIndex, String widgetText, int button, boolean doubleClick) throws Exception;
    default JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText, int button, boolean doubleClick) throws Exception {
        return uiClick(x, y, widgetIndex, widgetText, button, doubleClick);
    }
    default JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText,
                               int button, boolean doubleClick, boolean shift, boolean ctrl, boolean alt) throws Exception {
        return uiClick(x, y, widgetIndex, slotIndex, widgetText, button, doubleClick);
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
    default JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY, boolean shift, boolean ctrl, boolean alt) throws Exception {
        return uiScroll(x, y, deltaX, deltaY);
    }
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
