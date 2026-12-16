package dev.mcmcp.core.tools;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;

import java.util.List;

/**
 * Registers all always-available core Minecraft MCP tools.
 */
public final class CoreToolRegistrar {
    private CoreToolRegistrar() {}

    public static void registerAll(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registerSystemTools(registry, bridge, config);
        registerScreenshotTools(registry, bridge, config);
        registerWorldTools(registry, bridge);
        registerBlockTools(registry, bridge, config);
        registerItemTools(registry, bridge);
        registerPlayerTools(registry, bridge);
        registerActionTools(registry, bridge, config);
        registerUiTools(registry, bridge, config);
    }

    private static void registerSystemTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_get_capabilities",
                "Get MC MCP Bridge runtime status, loader/MC version, in-world state, config flags, and active/skipped optional mod integrations.",
                "system",
                JsonHelper.objectSchema().build(),
                args -> {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("mod_version", bridge.getModVersion());
                    obj.addProperty("loader", bridge.getLoaderName());
                    obj.addProperty("minecraft_version", bridge.getMinecraftVersion());
                    obj.addProperty("side", bridge.isClient() ? "client" : "dedicated_server");
                    obj.addProperty("in_world", bridge.isInWorld());
                    obj.addProperty("has_server", bridge.hasIntegratedOrDedicatedServer());
                    obj.addProperty("allow_actions", config.allowActions);
                    obj.addProperty("allow_commands", config.allowCommands);
                    obj.addProperty("tool_count", registry.size());
                    obj.add("integrations", registry.toIntegrationsJson());
                    return McpToolResult.json(obj);
                }
        ));

        registry.register(new McpTool(
                "mc_list_mods",
                "List mods currently loaded in this Minecraft instance, with optional substring filter on mod id or name.",
                "system",
                JsonHelper.objectSchema()
                        .stringProp("filter", "Optional case-insensitive filter matching mod id or display name")
                        .build(),
                args -> {
                    String filter = JsonHelper.getString(args, "filter", null);
                    JsonObject out = new JsonObject();
                    var arr = bridge.getLoadedModsJson(filter);
                    out.addProperty("count", arr.size());
                    out.add("mods", arr);
                    return McpToolResult.json(out);
                }
        ));
    }

    private static void registerScreenshotTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_take_screenshot",
                "Capture a live PNG screenshot of the Minecraft client window (or cropped to the currently open container GUI) and return it as an MCP image content block (and optionally save to disk).",
                "screenshot",
                JsonHelper.objectSchema()
                        .intProp("max_width", "Maximum output width in pixels (default from config, 0 = original)")
                        .intProp("max_height", "Maximum output height in pixels (default from config, 0 = original)")
                        .boolProp("crop_to_gui", "Crop screenshot tightly to the currently open container GUI bounds (default false)")
                        .boolProp("include_image", "Include base64 PNG image block in response (default true)")
                        .stringProp("save_path", "Optional file path to save the PNG screenshot on disk")
                        .build(),
                args -> {
                    int maxW = JsonHelper.getInt(args, "max_width", config.defaultScreenshotMaxWidth);
                    int maxH = JsonHelper.getInt(args, "max_height", config.defaultScreenshotMaxHeight);
                    boolean cropToGui = JsonHelper.getBoolean(args, "crop_to_gui", false);
                    boolean includeImg = JsonHelper.getBoolean(args, "include_image", true);
                    String savePath = JsonHelper.getString(args, "save_path", null);

                    GameBridge.ScreenshotData data = bridge.takeScreenshot(maxW, maxH, savePath, cropToGui);
                    JsonObject meta = new JsonObject();
                    meta.addProperty("width", data.width());
                    meta.addProperty("height", data.height());
                    meta.addProperty("original_width", data.originalWidth());
                    meta.addProperty("original_height", data.originalHeight());
                    meta.addProperty("cropped_to_gui", cropToGui);
                    meta.addProperty("bytes", data.pngBytes().length);
                    if (data.savedPath() != null) {
                        meta.addProperty("saved_path", data.savedPath());
                    }
                    return includeImg
                            ? McpToolResult.imageWithMetadata(data.pngBytes(), "image/png", meta)
                            : McpToolResult.json(meta);
                }
        ));
    }

    private static void registerWorldTools(McpToolRegistry registry, GameBridge bridge) {
        registry.register(new McpTool(
                "mc_get_world_info",
                "Get information about the current world/dimension: dimension ID, day/game time, weather, difficulty, biome, spawn point, build height, and players.",
                "world",
                JsonHelper.objectSchema().build(),
                args -> McpToolResult.json(bridge.getWorldInfo())
        ));
    }

    private static void registerBlockTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_get_block_info",
                "Inspect a block at (x, y, z) or the block the player is currently targeting: block ID, state properties, tags, fluid, light, and BlockEntity NBT/inventory.",
                "block",
                JsonHelper.objectSchema()
                        .intProp("x", "Block X coordinate (optional if use_targeted=true)")
                        .intProp("y", "Block Y coordinate (optional if use_targeted=true)")
                        .intProp("z", "Block Z coordinate (optional if use_targeted=true)")
                        .boolProp("use_targeted", "Inspect the block the player is currently looking at (default true if coordinates omitted)")
                        .boolProp("include_nbt", "Include serialized BlockEntity NBT/data when available (default true)")
                        .build(),
                args -> {
                    Integer x = JsonHelper.getNullableInt(args, "x");
                    Integer y = JsonHelper.getNullableInt(args, "y");
                    Integer z = JsonHelper.getNullableInt(args, "z");
                    boolean useTargeted = JsonHelper.getBoolean(args, "use_targeted", x == null || y == null || z == null);
                    boolean includeNbt = JsonHelper.getBoolean(args, "include_nbt", true);
                    return McpToolResult.json(bridge.getBlockInfo(x, y, z, useTargeted, includeNbt));
                }
        ));

        registry.register(new McpTool(
                "mc_scan_blocks",
                "Scan blocks in a cubic radius around the player or a center coordinate, with optional block ID/tag substring filter.",
                "block",
                JsonHelper.objectSchema()
                        .intProp("center_x", "Center X (defaults to player X)")
                        .intProp("center_y", "Center Y (defaults to player Y)")
                        .intProp("center_z", "Center Z (defaults to player Z)")
                        .intProp("radius", "Search radius in blocks (default 8, capped by config.maxScanRadius)")
                        .stringProp("filter", "Optional case-insensitive filter matching block ID or #tag")
                        .intProp("max_results", "Maximum matching blocks to return (default 100)")
                        .build(),
                args -> {
                    Integer cx = JsonHelper.getNullableInt(args, "center_x");
                    Integer cy = JsonHelper.getNullableInt(args, "center_y");
                    Integer cz = JsonHelper.getNullableInt(args, "center_z");
                    int radius = Math.max(1, Math.min(JsonHelper.getInt(args, "radius", 8), config.maxScanRadius));
                    String filter = JsonHelper.getString(args, "filter", null);
                    int maxResults = Math.max(1, Math.min(JsonHelper.getInt(args, "max_results", 100), 1000));
                    return McpToolResult.json(bridge.scanBlocks(cx, cy, cz, radius, filter, maxResults));
                }
        ));

        registry.register(new McpTool(
                "mc_inspect_machine",
                "Universal tech-mod machine & storage inspector (Mekanism, Thermal, Powah, GTCEu, AE2, Create, EnderIO, Immersive Engineering, Industrial Foregoing, RFTools, Fabric Tech, etc.). Reads Energy (FE/RF/EU/J/E), Fluid tanks, Chemical/Gas/Slurry tanks, Item handler slots, and machine telemetry from coordinates, open UI, or crosshair block.",
                "block",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .enumProp("side", "Optional block face for sided capability queries",
                                List.of("up", "down", "north", "south", "east", "west"), false)
                        .boolProp("from_open_ui", "If coordinates are omitted, prefer the backing machine of the currently open UI before crosshair (default true)")
                        .build(),
                args -> McpToolResult.json(bridge.inspectMachine(
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "side", null),
                        JsonHelper.getBoolean(args, "from_open_ui", true)))
        ));
    }

    private static void registerItemTools(McpToolRegistry registry, GameBridge bridge) {
        registry.register(new McpTool(
                "mc_get_inventory",
                "Get the player's inventory (selected slot, main hand, offhand, armor, hotbar, main slots) and optionally the currently open container's slots.",
                "item",
                JsonHelper.objectSchema()
                        .boolProp("include_tooltips", "Include rendered item tooltip lines (default false)")
                        .boolProp("include_container", "Include open container slots if a container screen is open (default true)")
                        .build(),
                args -> {
                    boolean tooltips = JsonHelper.getBoolean(args, "include_tooltips", false);
                    boolean container = JsonHelper.getBoolean(args, "include_container", true);
                    return McpToolResult.json(bridge.getInventory(tooltips, container));
                }
        ));

        registry.register(new McpTool(
                "mc_get_item_info",
                "Inspect detailed metadata of an item from a player inventory slot ('mainhand', 'offhand', 'head', 'chest', 'legs', 'feet', or numeric slot 0-35) OR by registry item_id (e.g. 'minecraft:diamond_pickaxe').",
                "item",
                JsonHelper.objectSchema()
                        .stringProp("slot", "Inventory slot name ('mainhand','offhand','head','chest','legs','feet') or slot index '0'..'35'")
                        .stringProp("item_id", "Registry item ID such as 'minecraft:iron_ingot' (used if slot is omitted)")
                        .boolProp("include_tooltips", "Include tooltip lines (default true)")
                        .boolProp("include_nbt", "Include NBT / data components summary (default true)")
                        .build(),
                args -> {
                    String slot = JsonHelper.getString(args, "slot", null);
                    String itemId = JsonHelper.getString(args, "item_id", null);
                    if ((slot == null || slot.isBlank()) && (itemId == null || itemId.isBlank())) {
                        slot = "mainhand";
                    }
                    boolean tooltips = JsonHelper.getBoolean(args, "include_tooltips", true);
                    boolean nbt = JsonHelper.getBoolean(args, "include_nbt", true);
                    return McpToolResult.json(bridge.getItemInfo(slot, itemId, tooltips, nbt));
                }
        ));

        registry.register(new McpTool(
                "mc_search_items",
                "Search all registered items in Minecraft (vanilla + modded) by keyword, mod ID, or item tag.",
                "item",
                JsonHelper.objectSchema()
                        .stringProp("query", "Case-insensitive substring matching item ID or display name")
                        .stringProp("mod_id", "Optional namespace/mod ID filter (e.g. 'minecraft', 'ae2', 'gtceu')")
                        .stringProp("tag", "Optional item tag filter (e.g. 'c:ingots' or 'minecraft:planks')")
                        .intProp("limit", "Maximum items to return (default 50, max 500)")
                        .intProp("offset", "Pagination offset (default 0)")
                        .build(),
                args -> {
                    String query = JsonHelper.getString(args, "query", null);
                    String modId = JsonHelper.getString(args, "mod_id", null);
                    String tag = JsonHelper.getString(args, "tag", null);
                    int limit = Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 50), 500));
                    int offset = Math.max(0, JsonHelper.getInt(args, "offset", 0));
                    return McpToolResult.json(bridge.searchItems(query, modId, tag, limit, offset));
                }
        ));
    }

    private static void registerPlayerTools(McpToolRegistry registry, GameBridge bridge) {
        registry.register(new McpTool(
                "mc_get_player_info",
                "Get full player state: name, UUID, gamemode, dimension, position, yaw/pitch, velocity, health, food, armor, XP, status effects, and targeted block/entity.",
                "player",
                JsonHelper.objectSchema()
                        .numberProp("raycast_distance", "Max raycast distance for targeted block/entity (default 6.0)")
                        .build(),
                args -> {
                    double dist = JsonHelper.getDouble(args, "raycast_distance", 6.0);
                    return McpToolResult.json(bridge.getPlayerInfo(dist));
                }
        ));

        registry.register(new McpTool(
                "mc_get_nearby_entities",
                "List entities near the player within radius, with optional type/name filter.",
                "player",
                JsonHelper.objectSchema()
                        .numberProp("radius", "Search radius in blocks (default 32, max 128)")
                        .stringProp("type_filter", "Optional case-insensitive filter matching entity type ID or name")
                        .intProp("limit", "Maximum entities to return (default 50)")
                        .build(),
                args -> {
                    double radius = Math.max(1.0, Math.min(JsonHelper.getDouble(args, "radius", 32.0), 128.0));
                    String filter = JsonHelper.getString(args, "type_filter", null);
                    int limit = Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 50), 200));
                    return McpToolResult.json(bridge.getNearbyEntities(radius, filter, limit));
                }
        ));
    }

    private static void registerActionTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_execute_command",
                "Execute a Minecraft slash command (leading '/' optional).",
                "action",
                JsonHelper.objectSchema()
                        .stringPropRequired("command", "Command to execute, e.g. 'time set day' or '/tp @s 0 100 0'")
                        .build(),
                args -> {
                    if (!config.allowCommands) return McpToolResult.error("Commands are disabled in mcmcp.json");
                    String cmd = JsonHelper.getString(args, "command", "");
                    return McpToolResult.json(bridge.executeCommand(cmd));
                }
        ));

        registry.register(new McpTool(
                "mc_send_chat",
                "Send a chat message as the player.",
                "action",
                JsonHelper.objectSchema()
                        .stringPropRequired("message", "Chat message text")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.sendChat(JsonHelper.getString(args, "message", "")));
                }
        ));

        registry.register(new McpTool(
                "mc_player_look",
                "Set player camera look direction either by explicit (yaw, pitch) OR by aiming at a world coordinate (target_x, target_y, target_z).",
                "action",
                JsonHelper.objectSchema()
                        .numberProp("yaw", "Target yaw in degrees")
                        .numberProp("pitch", "Target pitch in degrees (-90..90)")
                        .numberProp("target_x", "World X coordinate to look at")
                        .numberProp("target_y", "World Y coordinate to look at")
                        .numberProp("target_z", "World Z coordinate to look at")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.playerLook(
                            JsonHelper.getNullableDouble(args, "yaw"),
                            JsonHelper.getNullableDouble(args, "pitch"),
                            JsonHelper.getNullableDouble(args, "target_x"),
                            JsonHelper.getNullableDouble(args, "target_y"),
                            JsonHelper.getNullableDouble(args, "target_z")));
                }
        ));

        registry.register(new McpTool(
                "mc_player_move",
                "Hold player movement keys (forward/backward/left/right/jump/sneak/sprint) for duration_ticks (20 ticks = 1 second). Non-blocking.",
                "action",
                JsonHelper.objectSchema()
                        .boolProp("forward", "Move forward (W)")
                        .boolProp("backward", "Move backward (S)")
                        .boolProp("left", "Strafe left (A)")
                        .boolProp("right", "Strafe right (D)")
                        .boolProp("jump", "Hold jump (Space)")
                        .boolProp("sneak", "Hold sneak (Shift)")
                        .boolProp("sprint", "Hold sprint (Ctrl)")
                        .intProp("duration_ticks", "Duration in game ticks (default 10, max 200; 0 releases all keys)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    int ticks = Math.max(0, Math.min(JsonHelper.getInt(args, "duration_ticks", 10), 200));
                    return McpToolResult.json(bridge.playerMove(
                            JsonHelper.getBoolean(args, "forward", false),
                            JsonHelper.getBoolean(args, "backward", false),
                            JsonHelper.getBoolean(args, "left", false),
                            JsonHelper.getBoolean(args, "right", false),
                            JsonHelper.getBoolean(args, "jump", false),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getBoolean(args, "sprint", false),
                            ticks));
                }
        ));

        registry.register(new McpTool(
                "mc_select_hotbar",
                "Select a hotbar slot (0 to 8).",
                "action",
                JsonHelper.objectSchema()
                        .intPropRequired("slot", "Hotbar slot index 0..8")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.selectHotbar(JsonHelper.getInt(args, "slot", 0)));
                }
        ));

        registry.register(new McpTool(
                "mc_interact_block",
                "Right-click / interact with a block at (x, y, z) to open its GUI, press buttons, place blocks, etc.",
                "action",
                JsonHelper.objectSchema()
                        .intPropRequired("x", "Block X")
                        .intPropRequired("y", "Block Y")
                        .intPropRequired("z", "Block Z")
                        .enumProp("face", "Block face to click (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .boolProp("look_at", "Rotate player to face the block first (default true)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.interactBlock(
                            JsonHelper.getInt(args, "x", 0),
                            JsonHelper.getInt(args, "y", 0),
                            JsonHelper.getInt(args, "z", 0),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getBoolean(args, "look_at", true)));
                }
        ));

        registry.register(new McpTool(
                "mc_interact_entity",
                "Right-click / interact with an entity by its entity_id (from mc_get_nearby_entities or mc_get_player_info).",
                "action",
                JsonHelper.objectSchema()
                        .intPropRequired("entity_id", "Target entity numeric ID")
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.interactEntity(
                            JsonHelper.getInt(args, "entity_id", -1),
                            JsonHelper.getString(args, "hand", "main")));
                }
        ));

        registry.register(new McpTool(
                "mc_use_item",
                "Use the item currently held in the player's main or off hand (right-click in air).",
                "action",
                JsonHelper.objectSchema()
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.useItem(JsonHelper.getString(args, "hand", "main")));
                }
        ));

        registry.register(new McpTool(
                "mc_attack",
                "Attack a specific entity by entity_id, or left-click/swing at whatever is currently targeted.",
                "action",
                JsonHelper.objectSchema()
                        .intProp("entity_id", "Optional entity ID to attack; if omitted attacks crosshair target")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.attack(JsonHelper.getNullableInt(args, "entity_id")));
                }
        ));

        registry.register(new McpTool(
                "mc_drop_item",
                "Drop the currently held item (single item or entire stack).",
                "action",
                JsonHelper.objectSchema()
                        .boolProp("all", "Drop entire stack if true, single item if false (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.dropItem(JsonHelper.getBoolean(args, "all", false)));
                }
        ));
    }

    private static void registerUiTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_get_ui_info",
                "Inspect the currently open Minecraft Screen / GUI: screen metadata, interactive widgets (Vanilla, LDLib/GTCEu ModularUI, Mekanism, Thermal, AE2, FTB Library) with bounds & tooltips, UI fluid tanks & progress bars, classified container slot layout (input/output/fuel/upgrade/player inventory/hotbar), synced ContainerData, auto-probed backing machine energy/fluids/chemicals, and optional inline GUI screenshot.",
                "ui",
                JsonHelper.objectSchema()
                        .boolProp("include_empty_slots", "Include empty container slots in the slots array (default false)")
                        .boolProp("include_screenshot", "Also capture and return a live PNG screenshot alongside the UI JSON (default false)")
                        .boolProp("crop_to_gui", "When include_screenshot=true, crop tightly to the open container GUI bounds (default true)")
                        .build(),
                args -> {
                    boolean includeEmpty = JsonHelper.getBoolean(args, "include_empty_slots", false);
                    boolean includeShot = JsonHelper.getBoolean(args, "include_screenshot", false);
                    boolean cropToGui = JsonHelper.getBoolean(args, "crop_to_gui", true);
                    JsonObject uiInfo = bridge.getUiInfo(includeEmpty);
                    if (includeShot && bridge.isClient()) {
                        GameBridge.ScreenshotData shot = bridge.takeScreenshot(
                                config.defaultScreenshotMaxWidth, config.defaultScreenshotMaxHeight, null, cropToGui);
                        return McpToolResult.imageWithMetadata(shot.pngBytes(), "image/png", uiInfo);
                    }
                    return McpToolResult.json(uiInfo);
                }
        ));

        registry.register(new McpTool(
                "mc_ui_click",
                "Click inside the current Minecraft UI screen like a human player: moves real mouse cursor then dispatches click+release by GUI coordinates (x, y), slot_index, widget_index, or widget_text (supports buttons, tabs, fluid tanks, slots, etc.).",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("x", "GUI X coordinate")
                        .numberProp("y", "GUI Y coordinate")
                        .intProp("slot_index", "Container menu slot index from mc_get_ui_info")
                        .intProp("widget_index", "Widget index from mc_get_ui_info")
                        .stringProp("widget_text", "Case-insensitive substring matching widget text/label/id")
                        .intProp("button", "Mouse button: 0=left (default), 1=right, 2=middle")
                        .boolProp("double_click", "Dispatch double click (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiClick(
                            JsonHelper.getNullableDouble(args, "x"),
                            JsonHelper.getNullableDouble(args, "y"),
                            JsonHelper.getNullableInt(args, "widget_index"),
                            JsonHelper.getNullableInt(args, "slot_index"),
                            JsonHelper.getString(args, "widget_text", null),
                            JsonHelper.getInt(args, "button", 0),
                            JsonHelper.getBoolean(args, "double_click", false)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_hover",
                "Move the real mouse cursor over a GUI coordinate (x, y), slot_index, widget_index, or widget_text and return hover tooltips and item/widget info.",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("x", "GUI X coordinate")
                        .numberProp("y", "GUI Y coordinate")
                        .intProp("slot_index", "Container menu slot index")
                        .intProp("widget_index", "Widget index from mc_get_ui_info")
                        .stringProp("widget_text", "Case-insensitive substring matching widget text/label/id")
                        .build(),
                args -> McpToolResult.json(bridge.uiHover(
                        JsonHelper.getNullableDouble(args, "x"),
                        JsonHelper.getNullableDouble(args, "y"),
                        JsonHelper.getNullableInt(args, "widget_index"),
                        JsonHelper.getNullableInt(args, "slot_index"),
                        JsonHelper.getString(args, "widget_text", null)))
        ));

        registry.register(new McpTool(
                "mc_ui_drag",
                "Drag the mouse across the open UI screen (mouse press -> interpolated mouseDragged steps -> mouse release). Supports drag-splitting stacks across slots, dragging sliders/scrollbars, or dragging between GUI coordinates.",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("from_x", "Start GUI X coordinate (optional if from_slot provided)")
                        .numberProp("from_y", "Start GUI Y coordinate (optional if from_slot provided)")
                        .numberProp("to_x", "End GUI X coordinate (optional if to_slot provided)")
                        .numberProp("to_y", "End GUI Y coordinate (optional if to_slot provided)")
                        .intProp("from_slot", "Start container slot index")
                        .intProp("to_slot", "End container slot index")
                        .intProp("button", "Mouse button: 0=left (default), 1=right")
                        .intProp("steps", "Interpolation steps (default 8, max 40)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiDrag(
                            JsonHelper.getNullableDouble(args, "from_x"),
                            JsonHelper.getNullableDouble(args, "from_y"),
                            JsonHelper.getNullableDouble(args, "to_x"),
                            JsonHelper.getNullableDouble(args, "to_y"),
                            JsonHelper.getNullableInt(args, "from_slot"),
                            JsonHelper.getNullableInt(args, "to_slot"),
                            JsonHelper.getInt(args, "button", 0),
                            JsonHelper.getInt(args, "steps", 8)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_click_slot",
                "Click a container menu slot by slot_index (from mc_get_ui_info) using standard Minecraft ClickType semantics.",
                "ui",
                JsonHelper.objectSchema()
                        .intPropRequired("slot_index", "Container menu slot index (0-based, or -999 for outside screen)")
                        .enumProp("click_type", "ClickType: PICKUP, QUICK_MOVE, SWAP, CLONE, THROW, QUICK_CRAFT, PICKUP_ALL (default PICKUP)",
                                List.of("PICKUP", "QUICK_MOVE", "SWAP", "CLONE", "THROW", "QUICK_CRAFT", "PICKUP_ALL"), false)
                        .intProp("button", "Button/hotbar index (0=left, 1=right, or 0..8 for SWAP)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiClickSlot(
                            JsonHelper.getInt(args, "slot_index", 0),
                            JsonHelper.getString(args, "click_type", "PICKUP"),
                            JsonHelper.getInt(args, "button", 0)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_type_text",
                "Type text into the currently focused UI text field (EditBox) or a specified widget_index, optionally clearing it first or pressing Enter after.",
                "ui",
                JsonHelper.objectSchema()
                        .stringPropRequired("text", "Text to type")
                        .intProp("widget_index", "Optional EditBox widget index from mc_get_ui_info to focus first")
                        .boolProp("clear_first", "Clear existing text before typing (default false)")
                        .boolProp("submit", "Press Enter after typing (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiTypeText(
                            JsonHelper.getString(args, "text", ""),
                            JsonHelper.getNullableInt(args, "widget_index"),
                            JsonHelper.getBoolean(args, "clear_first", false),
                            JsonHelper.getBoolean(args, "submit", false)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_key_press",
                "Send a key press to the currently open UI screen (e.g. ESCAPE, ENTER, TAB, BACKSPACE, E, SPACE, UP, DOWN, LEFT, RIGHT, or raw GLFW key_code).",
                "ui",
                JsonHelper.objectSchema()
                        .stringProp("key", "Key name like 'ESCAPE', 'ENTER', 'TAB', 'BACKSPACE', 'SPACE', 'E', 'UP', 'DOWN', 'LEFT', 'RIGHT', 'F1'..'F12'")
                        .intProp("key_code", "Raw GLFW key code (overrides key name if provided)")
                        .boolProp("shift", "Hold Shift modifier")
                        .boolProp("ctrl", "Hold Control modifier")
                        .boolProp("alt", "Hold Alt modifier")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiKeyPress(
                            JsonHelper.getString(args, "key", null),
                            JsonHelper.getNullableInt(args, "key_code"),
                            JsonHelper.getBoolean(args, "shift", false),
                            JsonHelper.getBoolean(args, "ctrl", false),
                            JsonHelper.getBoolean(args, "alt", false)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_scroll",
                "Scroll the mouse wheel inside the currently open UI screen at (x, y).",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("x", "GUI X coordinate (defaults to screen center)")
                        .numberProp("y", "GUI Y coordinate (defaults to screen center)")
                        .numberProp("delta_x", "Horizontal scroll delta (default 0)")
                        .numberProp("delta_y", "Vertical scroll delta (positive = up, negative = down, default -1)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiScroll(
                            JsonHelper.getNullableDouble(args, "x"),
                            JsonHelper.getNullableDouble(args, "y"),
                            JsonHelper.getDouble(args, "delta_x", 0.0),
                            JsonHelper.getDouble(args, "delta_y", -1.0)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_close",
                "Close the currently open UI screen or container.",
                "ui",
                JsonHelper.objectSchema().build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiClose());
                }
        ));
    }
}
