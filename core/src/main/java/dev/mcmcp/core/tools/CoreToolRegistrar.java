package dev.mcmcp.core.tools;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.config.ModConfigManager;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.recipe.RecipeQuery;
import dev.mcmcp.core.integrations.JeiRecipes;
import dev.mcmcp.core.util.JsonHelper;

import java.util.List;

/**
 * Registers all always-available core Minecraft MCP tools.
 */
public final class CoreToolRegistrar {
    private CoreToolRegistrar() {}

    public static void registerAll(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registerSystemTools(registry, bridge, config);
        JavaDebugTools.register(registry, bridge);
        registerScreenshotTools(registry, bridge, config);
        registerWorldTools(registry, bridge);
        registerBlockTools(registry, bridge, config);
        registerItemTools(registry, bridge);
        registerRecipeTools(registry, bridge);
        registerPlayerTools(registry, bridge);
        registerActionTools(registry, bridge, config);
        registerUiTools(registry, bridge, config);
        registerConfigTools(registry, bridge, config);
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
                    obj.addProperty("allow_kubejs_eval", bridge.isModLoaded("kubejs") && config.kubeJsEvalDisabledReason() == null);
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

        registry.register(new McpTool(
                "mc_list_dimensions",
                "List all available/loaded dimensions (vanilla + modded) with current dimension indicator, coordinate scale, build height, sky/ceiling/bed/anchor flags, weather/time, spawn point, and players in each dimension.",
                "world",
                JsonHelper.objectSchema()
                        .stringProp("filter", "Optional case-insensitive substring filter matching dimension ID (e.g. 'nether', 'twilight', 'allthemodium')")
                        .build(),
                args -> McpToolResult.json(bridge.listDimensions(JsonHelper.getString(args, "filter", null)))
        ));

        registry.register(new McpTool(
                "mc_locate_biome",
                "Locate the nearest biome by exact ID (e.g. 'minecraft:cherry_grove'), tag (e.g. '#minecraft:is_forest'), or partial name (e.g. 'cherry'). Optionally target another dimension, specify origin (x,y,z), or pass list_only=true to browse registered biomes.",
                "world",
                JsonHelper.objectSchema()
                        .stringProp("biome", "Biome ID (e.g. 'minecraft:desert'), #tag (e.g. '#minecraft:is_jungle'), or substring filter (required unless list_only=true)")
                        .stringProp("dimension", "Optional target dimension ID (e.g. 'minecraft:the_nether'; defaults to current dimension)")
                        .intProp("x", "Optional origin X coordinate (defaults to player X, or 0 in another dimension)")
                        .intProp("y", "Optional origin Y coordinate (defaults to player Y, or 64 in another dimension)")
                        .intProp("z", "Optional origin Z coordinate (defaults to player Z, or 0 in another dimension)")
                        .intProp("radius", "Search radius in blocks (default 6400, max 16000)")
                        .intProp("horizontal_step", "Horizontal sampling step in blocks (default 32, range 8..128)")
                        .intProp("vertical_step", "Vertical sampling step in blocks (default 64, range 16..128)")
                        .boolProp("list_only", "If true, list matching registered biome IDs without searching terrain (default false)")
                        .build(),
                args -> {
                    String biome = JsonHelper.getString(args, "biome", null);
                    boolean listOnly = JsonHelper.getBoolean(args, "list_only", false);
                    if (!listOnly && (biome == null || biome.isBlank())) {
                        return McpToolResult.error("Parameter 'biome' is required unless list_only=true.");
                    }
                    int radius = Math.max(64, Math.min(JsonHelper.getInt(args, "radius", 6400), 16000));
                    int hStep = Math.max(8, Math.min(JsonHelper.getInt(args, "horizontal_step", 32), 128));
                    int vStep = Math.max(16, Math.min(JsonHelper.getInt(args, "vertical_step", 64), 128));
                    return McpToolResult.json(bridge.locateBiome(
                            biome,
                            JsonHelper.getString(args, "dimension", null),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            radius, hStep, vStep, listOnly));
                }
        ));

        registry.register(new McpTool(
                "mc_locate_structure",
                "Locate the nearest structure by exact ID (e.g. 'minecraft:fortress'), #tag (e.g. '#minecraft:village'), or partial name (e.g. 'village', 'ancient_city'). Optionally target another dimension, specify origin (x,y,z), skip already-explored chunks, or pass list_only=true to browse registered structures.",
                "world",
                JsonHelper.objectSchema()
                        .stringProp("structure", "Structure ID (e.g. 'minecraft:stronghold'), #tag (e.g. '#minecraft:village'), or substring filter (required unless list_only=true)")
                        .stringProp("dimension", "Optional target dimension ID (e.g. 'minecraft:the_nether'; defaults to current dimension)")
                        .intProp("x", "Optional origin X coordinate (defaults to player X, or 0 in another dimension)")
                        .intProp("y", "Optional origin Y coordinate (defaults to player Y, or 64 in another dimension)")
                        .intProp("z", "Optional origin Z coordinate (defaults to player Z, or 0 in another dimension)")
                        .intProp("radius_chunks", "Search radius in chunks (default 100 = 1600 blocks, max 250)")
                        .boolProp("skip_explored", "Skip structures in already-generated chunks (default false)")
                        .boolProp("list_only", "If true, list matching registered structure IDs without searching terrain (default false)")
                        .build(),
                args -> {
                    String structure = JsonHelper.getString(args, "structure", null);
                    boolean listOnly = JsonHelper.getBoolean(args, "list_only", false);
                    if (!listOnly && (structure == null || structure.isBlank())) {
                        return McpToolResult.error("Parameter 'structure' is required unless list_only=true.");
                    }
                    int radiusChunks = Math.max(1, Math.min(JsonHelper.getInt(args, "radius_chunks", 100), 250));
                    boolean skipExplored = JsonHelper.getBoolean(args, "skip_explored", false);
                    return McpToolResult.json(bridge.locateStructure(
                            structure,
                            JsonHelper.getString(args, "dimension", null),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            radiusChunks, skipExplored, listOnly));
                }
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

    private static void registerRecipeTools(McpToolRegistry registry, GameBridge bridge) {
        registry.register(new McpTool(
                "mc_list_recipe_types",
                "List all loaded recipe types and recipe counts, including modded machines. Use the type IDs in mc_search_recipes.",
                "recipe",
                recipeSchema()
                        .stringProp("query", "Case-insensitive substring of the recipe type ID")
                        .stringProp("mod_id", "Exact recipe ID namespace, e.g. minecraft or kubejs")
                        .build(),
                args -> recipeResult(bridge, args, RecipeQuery.types(args))
        ));
        registry.register(new McpTool(
                "mc_search_recipes",
                "Browse loaded vanilla, data pack and modded recipes by ID, type, ingredients or products. "
                        + "Filters combine with AND. Omit filters to page through all recipes. Dynamic recipes may omit inputs or outputs.",
                "recipe",
                recipeSchema()
                        .stringProp("query", "Keyword in recipe ID, type, serializer, input or output (including item display names)")
                        .stringProp("input", "Ingredient ID, keyword or #tag, e.g. minecraft:oak_planks or #minecraft:planks")
                        .stringProp("output", "Product ID or keyword, e.g. minecraft:iron_ingot")
                        .stringProp("type", "Exact loaded type ID, e.g. minecraft:smelting or gtceu:assembler")
                        .stringProp("mod_id", "Exact recipe ID namespace (independent of machine or output namespace)")
                        .intProp("limit", "Results per page (default 20, max 100)")
                        .intProp("offset", "Number of matching recipes to skip (default 0)")
                        .boolProp("include_details", "Include ingredient slots and serialized recipe data when available (default false)")
                        .build(),
                args -> recipeResult(bridge, args, RecipeQuery.search(args))
        ));
        registry.register(new McpTool(
                "mc_get_recipe",
                "Look up one loaded recipe by exact ID. Includes available amounts, pattern, processing parameters and mod-specific data.",
                "recipe",
                recipeSchema().stringPropRequired("recipe_id", "Recipe ID from mc_search_recipes").build(),
                args -> recipeResult(bridge, args, RecipeQuery.get(args))
        ));
    }

    private static JsonHelper.SchemaBuilder recipeSchema() {
        return JsonHelper.objectSchema().enumProp("source",
                "Use the live recipe manager (default) or the client JEI catalog for viewer-only recipes. Use the same source when fetching an ID.",
                List.of("manager", "jei"), false);
    }

    private static McpToolResult recipeResult(GameBridge bridge, JsonObject args, RecipeQuery query) throws Exception {
        return switch (JsonHelper.getString(args, "source", "manager")) {
            case "manager" -> McpToolResult.json(bridge.queryRecipes(query));
            case "jei" -> McpToolResult.json(JeiRecipes.query(bridge, query));
            default -> McpToolResult.error("Expected source 'manager' or 'jei'.");
        };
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
                "Execute a Minecraft slash command (leading '/' optional). On singleplayer/dedicated server, runs via the server command dispatcher with full output feedback capture, return value, and optional dimension/position overrides. On remote multiplayer servers (or when as_client=true), sends via the client command packet.",
                "action",
                JsonHelper.objectSchema()
                        .stringPropRequired("command", "Command to execute, e.g. 'time set day', 'seed', 'tp @s 0 100 0', or 'locate biome minecraft:cherry_grove'")
                        .stringProp("dimension", "Optional dimension ID to execute the command in (e.g. 'minecraft:the_nether'; server-side only)")
                        .numberProp("x", "Optional execution origin X coordinate (server-side only)")
                        .numberProp("y", "Optional execution origin Y coordinate (server-side only)")
                        .numberProp("z", "Optional execution origin Z coordinate (server-side only)")
                        .boolProp("as_console", "Run from server console context instead of the player's entity/position (default false)")
                        .boolProp("as_client", "Force sending through the client chat command packet instead of the integrated server dispatcher (default false)")
                        .build(),
                args -> {
                    if (!config.allowCommands) return McpToolResult.error("Commands are disabled in mcmcp.json");
                    String cmd = JsonHelper.getString(args, "command", "");
                    return McpToolResult.json(bridge.executeCommand(
                            cmd,
                            JsonHelper.getString(args, "dimension", null),
                            JsonHelper.getNullableDouble(args, "x"),
                            JsonHelper.getNullableDouble(args, "y"),
                            JsonHelper.getNullableDouble(args, "z"),
                            JsonHelper.getBoolean(args, "as_client", false),
                            JsonHelper.getBoolean(args, "as_console", false)));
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
                "Rotate player camera direction by absolute (yaw, pitch), relative (delta_yaw, delta_pitch), aiming at a world coordinate (target_x, target_y, target_z), or aiming at an entity_id.",
                "action",
                JsonHelper.objectSchema()
                        .numberProp("yaw", "Absolute target yaw in degrees")
                        .numberProp("pitch", "Absolute target pitch in degrees (-90..90)")
                        .numberProp("delta_yaw", "Relative yaw offset to add in degrees (e.g. +90 turn right, -90 turn left)")
                        .numberProp("delta_pitch", "Relative pitch offset to add in degrees (e.g. -15 look up, +15 look down)")
                        .numberProp("target_x", "World X coordinate to look at")
                        .numberProp("target_y", "World Y coordinate to look at")
                        .numberProp("target_z", "World Z coordinate to look at")
                        .intProp("entity_id", "Entity numeric ID to look at")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.playerLook(
                            JsonHelper.getNullableDouble(args, "yaw"),
                            JsonHelper.getNullableDouble(args, "pitch"),
                            JsonHelper.getNullableDouble(args, "delta_yaw"),
                            JsonHelper.getNullableDouble(args, "delta_pitch"),
                            JsonHelper.getNullableDouble(args, "target_x"),
                            JsonHelper.getNullableDouble(args, "target_y"),
                            JsonHelper.getNullableDouble(args, "target_z"),
                            JsonHelper.getNullableInt(args, "entity_id")));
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
                "Right-click (or left-click) a block/machine at (x, y, z) or the block under crosshair, with optional Shift/sneak modifier, hand selection, and hold duration.",
                "action",
                JsonHelper.objectSchema()
                        .intProp("x", "Block X (omit x/y/z to target crosshair block)")
                        .intProp("y", "Block Y")
                        .intProp("z", "Block Z")
                        .enumProp("button", "Mouse button: 'right' (default) or 'left'", List.of("right", "left"), false)
                        .enumProp("face", "Block face to click (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .boolProp("sneak", "Hold Shift/sneak while clicking the block (default false)")
                        .boolProp("look_at", "Rotate player to face the block first (default true)")
                        .intProp("hold_ticks", "Optional hold duration in ticks (default 0/1 = single click, >1 holds click)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    String button = JsonHelper.getString(args, "button", "right");
                    int holdTicks = JsonHelper.getInt(args, "hold_ticks", 0);
                    return McpToolResult.json(bridge.clickBlock(
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            button,
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getBoolean(args, "look_at", true),
                            holdTicks));
                }
        ));

        registry.register(new McpTool(
                "mc_click_block",
                "Left-click or right-click a block/machine (with or without Shift/sneak), either at (x, y, z) or on the block currently looked at.",
                "action",
                JsonHelper.objectSchema()
                        .intProp("x", "Block X (omit x/y/z to target crosshair block)")
                        .intProp("y", "Block Y")
                        .intProp("z", "Block Z")
                        .enumProp("button", "Mouse button: 'right' (default) or 'left'", List.of("right", "left"), false)
                        .enumProp("face", "Block face to click (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .enumProp("hand", "Hand to use for right-click (default 'main')", List.of("main", "off"), false)
                        .boolProp("sneak", "Hold Shift/sneak while clicking (default false)")
                        .boolProp("look_at", "Rotate player to face the block first (default true)")
                        .intProp("hold_ticks", "Optional ticks to keep holding mouse button (default 1 = single click, max 200)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.clickBlock(
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            JsonHelper.getString(args, "button", "right"),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getBoolean(args, "look_at", true),
                            JsonHelper.getInt(args, "hold_ticks", 1)));
                }
        ));

        registry.register(new McpTool(
                "mc_interact_entity",
                "Right-click / interact with an entity by its entity_id (with optional Shift/sneak and look_at).",
                "action",
                JsonHelper.objectSchema()
                        .intPropRequired("entity_id", "Target entity numeric ID")
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .boolProp("sneak", "Hold Shift/sneak while interacting (default false)")
                        .boolProp("look_at", "Rotate player to face the entity first (default true)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.interactEntity(
                            JsonHelper.getInt(args, "entity_id", -1),
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getBoolean(args, "look_at", true)));
                }
        ));

        registry.register(new McpTool(
                "mc_use_item",
                "Use the held item with left or right click, with or without Shift/sneak, targeting air, a block (by coordinates or crosshair), or an entity (by entity_id or crosshair).",
                "action",
                JsonHelper.objectSchema()
                        .enumProp("hand", "Hand to use: 'main' (default) or 'off'", List.of("main", "off"), false)
                        .enumProp("button", "Mouse button: 'right' (default) or 'left'", List.of("right", "left"), false)
                        .boolProp("sneak", "Hold Shift/sneak while using item (default false)")
                        .enumProp("target_type", "Target mode: 'air' (default unless coords/entity_id given), 'block', or 'entity'", List.of("air", "block", "entity"), false)
                        .intProp("x", "Target block X (when target_type='block')")
                        .intProp("y", "Target block Y (when target_type='block')")
                        .intProp("z", "Target block Z (when target_type='block')")
                        .enumProp("face", "Target block face (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .intProp("entity_id", "Target entity ID (when target_type='entity')")
                        .boolProp("look_at", "Rotate player toward target block/entity first (default true)")
                        .intProp("hold_ticks", "Optional ticks to keep holding the button (e.g. bow charge, eating, mining; max 200)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.useItem(
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getString(args, "button", "right"),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getString(args, "target_type", null),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getNullableInt(args, "entity_id"),
                            JsonHelper.getBoolean(args, "look_at", true),
                            JsonHelper.getInt(args, "hold_ticks", 0)));
                }
        ));

        registry.register(new McpTool(
                "mc_attack",
                "Left-click / attack an entity by entity_id, left-click a block at (x, y, z), or swing at whatever is currently targeted, with optional Shift/sneak.",
                "action",
                JsonHelper.objectSchema()
                        .intProp("entity_id", "Optional entity ID to attack")
                        .intProp("x", "Optional block X to left-click/start breaking")
                        .intProp("y", "Optional block Y")
                        .intProp("z", "Optional block Z")
                        .enumProp("face", "Block face for block left-click (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .boolProp("sneak", "Hold Shift/sneak while attacking (default false)")
                        .boolProp("look_at", "Rotate player toward target first (default true)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.attack(
                            JsonHelper.getNullableInt(args, "entity_id"),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getBoolean(args, "sneak", false),
                            JsonHelper.getBoolean(args, "look_at", true)));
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
                "Click inside the current Minecraft UI screen like a human player: moves real mouse cursor then dispatches click+release by GUI coordinates (x, y), slot_index, widget_index, or widget_text (supports buttons, tabs, fluid tanks, slots, etc., plus optional Shift/Ctrl/Alt modifiers).",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("x", "GUI X coordinate")
                        .numberProp("y", "GUI Y coordinate")
                        .intProp("slot_index", "Container menu slot index from mc_get_ui_info")
                        .intProp("widget_index", "Widget index from mc_get_ui_info")
                        .stringProp("widget_text", "Case-insensitive substring matching widget text/label/id/tooltip")
                        .intProp("button", "Mouse button: 0=left (default), 1=right, 2=middle")
                        .boolProp("double_click", "Dispatch double click (default false)")
                        .boolProp("shift", "Hold Shift modifier during click (works with Screen.hasShiftDown() across all modded UIs)")
                        .boolProp("ctrl", "Hold Ctrl modifier during click")
                        .boolProp("alt", "Hold Alt modifier during click")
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
                            JsonHelper.getBoolean(args, "double_click", false),
                            JsonHelper.getBoolean(args, "shift", false),
                            JsonHelper.getBoolean(args, "ctrl", false),
                            JsonHelper.getBoolean(args, "alt", false)));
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
                "Scroll the mouse wheel inside the currently open UI screen at (x, y), with optional Shift/Ctrl/Alt modifiers.",
                "ui",
                JsonHelper.objectSchema()
                        .numberProp("x", "GUI X coordinate (defaults to screen center)")
                        .numberProp("y", "GUI Y coordinate (defaults to screen center)")
                        .numberProp("delta_x", "Horizontal scroll delta (default 0)")
                        .numberProp("delta_y", "Vertical scroll delta (positive = up, negative = down, default -1)")
                        .boolProp("shift", "Hold Shift modifier during scroll")
                        .boolProp("ctrl", "Hold Ctrl modifier during scroll")
                        .boolProp("alt", "Hold Alt modifier during scroll")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.uiScroll(
                            JsonHelper.getNullableDouble(args, "x"),
                            JsonHelper.getNullableDouble(args, "y"),
                            JsonHelper.getDouble(args, "delta_x", 0.0),
                            JsonHelper.getDouble(args, "delta_y", -1.0),
                            JsonHelper.getBoolean(args, "shift", false),
                            JsonHelper.getBoolean(args, "ctrl", false),
                            JsonHelper.getBoolean(args, "alt", false)));
                }
        ));

        registry.register(new McpTool(
                "mc_ui_open",
                "Open a UI screen: player 'inventory', 'pause' menu, a machine/container 'block' at (x,y,z) or crosshair, an 'entity' UI (villager/chest-boat/etc.), or a held 'item' GUI (backpack/wireless terminal/wand).",
                "ui",
                JsonHelper.objectSchema()
                        .enumProp("type", "UI type to open: 'inventory', 'pause', 'block', 'entity', or 'item' (auto-detected if omitted)",
                                List.of("inventory", "pause", "block", "entity", "item"), false)
                        .intProp("x", "Target block X (for type='block')")
                        .intProp("y", "Target block Y (for type='block')")
                        .intProp("z", "Target block Z (for type='block')")
                        .intProp("entity_id", "Target entity ID (for type='entity')")
                        .enumProp("face", "Block face (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .enumProp("hand", "Hand to use (default 'main')", List.of("main", "off"), false)
                        .boolProp("sneak", "Hold Shift/sneak while opening (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.openUi(
                            JsonHelper.getString(args, "type", null),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            JsonHelper.getNullableInt(args, "entity_id"),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getString(args, "hand", "main"),
                            JsonHelper.getBoolean(args, "sneak", false)));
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

    private static void registerConfigTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mc_config_list",
                "List all mod configurations across NeoForge/Forge live ModConfigs and disk config files (config/, <world>/serverconfig/, defaultconfigs/) in TOML, JSON/JSON5, properties/cfg, and YAML.",
                "config",
                JsonHelper.objectSchema()
                        .stringProp("mod_id", "Optional filter by mod ID substring")
                        .stringProp("query", "Optional substring filter matching file path, name, or mod ID")
                        .enumProp("scope", "Filter by config scope/type: 'all' (default), 'common', 'client', 'server', 'startup', 'config', 'serverconfig', 'defaultconfigs'",
                                List.of("all", "common", "client", "server", "startup", "config", "serverconfig", "defaultconfigs"), false)
                        .stringProp("format", "Optional format filter (e.g. 'toml', 'json', 'json5', 'properties')")
                        .build(),
                args -> McpToolResult.json(ModConfigManager.listConfigs(
                        bridge,
                        JsonHelper.getString(args, "mod_id", null),
                        JsonHelper.getString(args, "query", null),
                        JsonHelper.getString(args, "scope", "all"),
                        JsonHelper.getString(args, "format", null)))
        ));

        registry.register(new McpTool(
                "mc_config_get",
                "Read a mod configuration by relative file path or mod_id, returning parsed structured values, live in-memory values (if NeoForge/Forge ModConfig), and optionally raw text.",
                "config",
                JsonHelper.objectSchema()
                        .stringProp("file", "Config file ID from mc_config_list (e.g. 'mcmcp.json', 'useless_mod-common.toml', 'serverconfig/foo-server.toml')")
                        .stringProp("mod_id", "Mod ID to resolve config automatically if 'file' is omitted")
                        .enumProp("type", "Optional config type disambiguator when using mod_id: 'common', 'client', 'server', 'startup'",
                                List.of("common", "client", "server", "startup"), false)
                        .boolProp("include_raw", "Include raw file text content (default false)")
                        .build(),
                args -> McpToolResult.json(ModConfigManager.getConfig(
                        bridge,
                        JsonHelper.getString(args, "file", null),
                        JsonHelper.getString(args, "mod_id", null),
                        JsonHelper.getString(args, "type", null),
                        JsonHelper.getBoolean(args, "include_raw", false)))
        ));

        registry.register(new McpTool(
                "mc_config_form",
                "View a mod configuration as a structured form schema grouped by sections, showing every field's dotted path, type, current value, default value, min/max range, enum allowed_values, comments, and restart requirements.",
                "config",
                JsonHelper.objectSchema()
                        .stringProp("file", "Config file ID from mc_config_list")
                        .stringProp("mod_id", "Mod ID to resolve config automatically if 'file' is omitted")
                        .enumProp("type", "Optional config type when using mod_id: 'common', 'client', 'server', 'startup'",
                                List.of("common", "client", "server", "startup"), false)
                        .stringProp("section", "Optional substring filter on section name")
                        .stringProp("query", "Optional substring filter on field path, label, or comment")
                        .build(),
                args -> McpToolResult.json(ModConfigManager.getConfigForm(
                        bridge,
                        JsonHelper.getString(args, "file", null),
                        JsonHelper.getString(args, "mod_id", null),
                        JsonHelper.getString(args, "type", null),
                        JsonHelper.getString(args, "section", null),
                        JsonHelper.getString(args, "query", null)))
        ));

        registry.register(new McpTool(
                "mc_config_set",
                "Modify and save one or more values in a mod configuration (updates live NeoForge/Forge ModConfig in-memory + saves to disk preserving comments for TOML/properties, or pretty-prints JSON). Validates against live ModConfigSpec ranges/types when available.",
                "config",
                JsonHelper.objectSchema()
                        .stringProp("file", "Config file ID from mc_config_list")
                        .stringProp("mod_id", "Mod ID to resolve config automatically if 'file' is omitted")
                        .enumProp("type", "Optional config type when using mod_id: 'common', 'client', 'server', 'startup'",
                                List.of("common", "client", "server", "startup"), false)
                        .stringProp("path", "Single dotted config key path to update (e.g. 'general.maxRange' or 'allowActions')")
                        .anyProp("value", "New value for single 'path' (boolean, integer, number, string, or array)")
                        .objectProp("updates", "Batch map of dotted key paths to new values, e.g. {\"a.b\": 10, \"a.c\": true}")
                        .boolProp("create_backup", "Create a .bak backup file before saving (default false)")
                        .boolProp("dry_run", "Validate changes without modifying live config or writing to disk (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    JsonElement singleVal = args.has("value") ? args.get("value") : null;
                    JsonObject batch = (args.has("updates") && args.get("updates").isJsonObject())
                            ? args.getAsJsonObject("updates") : null;
                    return McpToolResult.json(ModConfigManager.setConfigValues(
                            bridge,
                            JsonHelper.getString(args, "file", null),
                            JsonHelper.getString(args, "mod_id", null),
                            JsonHelper.getString(args, "type", null),
                            JsonHelper.getString(args, "path", null),
                            singleVal,
                            batch,
                            JsonHelper.getBoolean(args, "create_backup", false),
                            JsonHelper.getBoolean(args, "dry_run", false)));
                }
        ));
    }
}
