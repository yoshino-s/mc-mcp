package dev.mcmcp.core.mcp;

import com.google.gson.JsonObject;

/**
 * Single MCP tool definition and handler.
 */
public final class McpTool {
    @FunctionalInterface
    public interface Handler {
        McpToolResult execute(JsonObject args) throws Exception;
    }

    private final String name;
    private final String description;
    private final String category;
    private final JsonObject inputSchema;
    private final Handler handler;

    public McpTool(String name, String description, String category, JsonObject inputSchema, Handler handler) {
        this.name = name;
        this.description = description;
        this.category = category;
        this.inputSchema = inputSchema != null ? inputSchema : defaultEmptySchema();
        this.handler = handler;
    }

    private static JsonObject defaultEmptySchema() {
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", new JsonObject());
        return s;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public String category() {
        return category;
    }

    public JsonObject inputSchema() {
        return inputSchema;
    }

    public McpToolResult call(JsonObject args) {
        try {
            return handler.execute(args != null ? args : new JsonObject());
        } catch (Throwable t) {
            String msg = t.getMessage();
            if (msg == null || msg.isBlank()) msg = t.getClass().getSimpleName();
            return McpToolResult.error(t.getClass().getSimpleName() + ": " + msg);
        }
    }

    public JsonObject toMcpDefinition() {
        JsonObject def = new JsonObject();
        def.addProperty("name", name);
        def.addProperty("description", description);
        def.add("inputSchema", inputSchema);
        return def;
    }
}
