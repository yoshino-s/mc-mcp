package dev.mcmcp.core.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.JsonHelper;

import java.util.List;

/**
 * Implements JSON-RPC 2.0 & Model Context Protocol (MCP 2025-03-26 / 2024-11-05).
 */
public class McpProtocolHandler {
    public static final String LATEST_PROTOCOL_VERSION = "2025-03-26";
    private static final List<String> SUPPORTED_VERSIONS = List.of(
            "2025-06-18",
            "2025-03-26",
            "2024-11-05"
    );

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final GameBridge bridge;
    private final McpToolRegistry registry;

    public McpProtocolHandler(GameBridge bridge, McpToolRegistry registry) {
        this.bridge = bridge;
        this.registry = registry;
    }

    /**
     * Handle a raw JSON-RPC payload (single request or batch).
     * Returns null if the message contained only notifications (no response required).
     */
    public String handleRawMessage(String rawBody) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(rawBody);
        } catch (Exception e) {
            return GSON.toJson(errorResponse(JsonNull.INSTANCE, -32700, "Parse error: " + e.getMessage()));
        }

        if (parsed.isJsonArray()) {
            JsonArray batch = parsed.getAsJsonArray();
            if (batch.isEmpty()) {
                return GSON.toJson(errorResponse(JsonNull.INSTANCE, -32600, "Invalid Request: empty batch"));
            }
            JsonArray responses = new JsonArray();
            for (JsonElement elem : batch) {
                JsonObject resp = handleSingle(elem);
                if (resp != null) responses.add(resp);
            }
            return responses.isEmpty() ? null : GSON.toJson(responses);
        }

        if (parsed.isJsonObject()) {
            JsonObject resp = handleSingle(parsed);
            return resp == null ? null : GSON.toJson(resp);
        }

        return GSON.toJson(errorResponse(JsonNull.INSTANCE, -32600, "Invalid Request"));
    }

    private JsonObject handleSingle(JsonElement elem) {
        if (!elem.isJsonObject()) {
            return errorResponse(JsonNull.INSTANCE, -32600, "Invalid Request");
        }
        JsonObject req = elem.getAsJsonObject();
        boolean hasId = req.has("id") && !req.get("id").isJsonNull();
        JsonElement id = hasId ? req.get("id") : null;
        String method = JsonHelper.getString(req, "method", null);
        if (method == null || method.isBlank()) {
            return hasId ? errorResponse(id, -32600, "Missing method") : null;
        }
        JsonObject params = JsonHelper.requireNonNullObj(req.get("params"));

        // Notifications do not produce a response
        if (!hasId || method.startsWith("notifications/")) {
            return null;
        }

        try {
            return switch (method) {
                case "initialize" -> okResponse(id, handleInitialize(params));
                case "ping" -> okResponse(id, new JsonObject());
                case "tools/list" -> okResponse(id, handleToolsList());
                case "tools/call" -> okResponse(id, handleToolsCall(params));
                case "resources/list" -> okResponse(id, handleResourcesList());
                case "resources/read" -> okResponse(id, handleResourcesRead(params));
                case "prompts/list" -> okResponse(id, handlePromptsList());
                default -> errorResponse(id, -32601, "Method not found: " + method);
            };
        } catch (IllegalArgumentException e) {
            return errorResponse(id, -32602, e.getMessage());
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return errorResponse(id, -32603, "Internal error: " + msg);
        }
    }

    private JsonObject handleInitialize(JsonObject params) {
        String requestedVersion = JsonHelper.getString(params, "protocolVersion", LATEST_PROTOCOL_VERSION);
        String negotiated = SUPPORTED_VERSIONS.contains(requestedVersion) ? requestedVersion : LATEST_PROTOCOL_VERSION;

        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", negotiated);

        JsonObject capabilities = new JsonObject();
        JsonObject toolsCap = new JsonObject();
        toolsCap.addProperty("listChanged", false);
        capabilities.add("tools", toolsCap);

        JsonObject resourcesCap = new JsonObject();
        resourcesCap.addProperty("subscribe", false);
        resourcesCap.addProperty("listChanged", false);
        capabilities.add("resources", resourcesCap);

        result.add("capabilities", capabilities);

        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", "mc-mcp-bridge");
        serverInfo.addProperty("version", bridge.getModVersion());
        result.add("serverInfo", serverInfo);

        StringBuilder instructions = new StringBuilder();
        instructions.append("Minecraft MCP Bridge running on ")
                .append(bridge.getLoaderName())
                .append(" / Minecraft ")
                .append(bridge.getMinecraftVersion())
                .append(". Call mc_get_capabilities first to inspect active optional mod integrations.");
        result.addProperty("instructions", instructions.toString());

        return result;
    }

    private JsonObject handleToolsList() {
        JsonObject res = new JsonObject();
        res.add("tools", registry.toMcpToolsArray());
        return res;
    }

    private JsonObject handleToolsCall(JsonObject params) {
        String name = JsonHelper.getString(params, "name", null);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: name");
        }
        McpTool tool = registry.get(name);
        if (tool == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }
        JsonObject arguments = JsonHelper.requireNonNullObj(params.get("arguments"));
        McpToolResult toolResult = tool.call(arguments);
        return toolResult.toMcpJson();
    }

    private JsonObject handleResourcesList() {
        JsonArray resources = new JsonArray();
        resources.add(resourceDef("minecraft://status", "Bridge Status & Capabilities",
                "Current Minecraft loader, version, in-world state, and enabled conditional mod integrations", "application/json"));
        resources.add(resourceDef("minecraft://world", "World Snapshot",
                "Current world dimension, time, weather, biome, and spawn info", "application/json"));
        resources.add(resourceDef("minecraft://player", "Player Snapshot",
                "Current player position, rotation, vitals, effects, and targeted block/entity", "application/json"));
        resources.add(resourceDef("minecraft://ui", "Current UI Screen",
                "Currently open screen, interactive widgets, and container slots", "application/json"));
        resources.add(resourceDef("minecraft://mods", "Loaded Mods",
                "List of all mods loaded in this Minecraft instance", "application/json"));

        JsonObject res = new JsonObject();
        res.add("resources", resources);
        return res;
    }

    private JsonObject resourceDef(String uri, String name, String desc, String mime) {
        JsonObject o = new JsonObject();
        o.addProperty("uri", uri);
        o.addProperty("name", name);
        o.addProperty("description", desc);
        o.addProperty("mimeType", mime);
        return o;
    }

    private JsonObject handleResourcesRead(JsonObject params) throws Exception {
        String uri = JsonHelper.getString(params, "uri", "");
        JsonElement payload = switch (uri) {
            case "minecraft://status" -> buildStatusSnapshot();
            case "minecraft://world" -> bridge.getWorldInfo();
            case "minecraft://player" -> bridge.getPlayerInfo(5.0);
            case "minecraft://ui" -> bridge.getUiInfo(false);
            case "minecraft://mods" -> bridge.getLoadedModsJson(null);
            default -> throw new IllegalArgumentException("Unknown resource URI: " + uri);
        };

        JsonObject entry = new JsonObject();
        entry.addProperty("uri", uri);
        entry.addProperty("mimeType", "application/json");
        entry.addProperty("text", GSON.toJson(payload));

        JsonArray contents = new JsonArray();
        contents.add(entry);

        JsonObject res = new JsonObject();
        res.add("contents", contents);
        return res;
    }

    private JsonObject handlePromptsList() {
        JsonObject res = new JsonObject();
        res.add("prompts", new JsonArray());
        return res;
    }

    public JsonObject buildStatusSnapshot() {
        JsonObject status = new JsonObject();
        status.addProperty("ok", true);
        status.addProperty("mod_version", bridge.getModVersion());
        status.addProperty("loader", bridge.getLoaderName());
        status.addProperty("minecraft_version", bridge.getMinecraftVersion());
        status.addProperty("side", bridge.isClient() ? "client" : "dedicated_server");
        status.addProperty("in_world", bridge.isInWorld());
        status.addProperty("has_server", bridge.hasIntegratedOrDedicatedServer());
        status.addProperty("tool_count", registry.size());
        status.add("integrations", registry.toIntegrationsJson());
        return status;
    }

    private static JsonObject okResponse(JsonElement id, JsonObject result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id);
        resp.add("result", result);
        return resp;
    }

    private static JsonObject errorResponse(JsonElement id, int code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message != null ? message : "Unknown error");

        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id != null ? id : JsonNull.INSTANCE);
        resp.add("error", err);
        return resp;
    }
}
