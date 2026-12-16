package dev.mcmcp.core.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Result returned by an MCP tool call. Supports text and base64 image content blocks.
 */
public class McpToolResult {
    private final List<JsonObject> content = new ArrayList<>();
    private final boolean isError;

    private McpToolResult(boolean isError) {
        this.isError = isError;
    }

    public static McpToolResult text(String text) {
        McpToolResult r = new McpToolResult(false);
        r.addText(text);
        return r;
    }

    public static McpToolResult json(JsonElement element) {
        McpToolResult r = new McpToolResult(false);
        r.addText(element.toString());
        return r;
    }

    public static McpToolResult error(String message) {
        McpToolResult r = new McpToolResult(true);
        JsonObject errObj = new JsonObject();
        errObj.addProperty("error", message);
        r.addText(errObj.toString());
        return r;
    }

    public static McpToolResult imageWithMetadata(byte[] pngBytes, String mimeType, JsonObject metadata) {
        McpToolResult r = new McpToolResult(false);
        if (metadata != null) {
            r.addText(metadata.toString());
        }
        if (pngBytes != null && pngBytes.length > 0) {
            r.addImage(pngBytes, mimeType);
        }
        return r;
    }

    public McpToolResult addText(String text) {
        JsonObject block = new JsonObject();
        block.addProperty("type", "text");
        block.addProperty("text", text != null ? text : "");
        content.add(block);
        return this;
    }

    public McpToolResult addImage(byte[] bytes, String mimeType) {
        JsonObject block = new JsonObject();
        block.addProperty("type", "image");
        block.addProperty("data", Base64.getEncoder().encodeToString(bytes));
        block.addProperty("mimeType", mimeType != null ? mimeType : "image/png");
        content.add(block);
        return this;
    }

    public boolean isError() {
        return isError;
    }

    public JsonObject toMcpJson() {
        JsonObject obj = new JsonObject();
        JsonArray arr = new JsonArray();
        for (JsonObject c : content) {
            arr.add(c);
        }
        obj.add("content", arr);
        if (isError) {
            obj.addProperty("isError", true);
        }
        return obj;
    }
}
