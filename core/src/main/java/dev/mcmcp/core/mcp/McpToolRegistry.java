package dev.mcmcp.core.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registry of all active MCP tools and conditional mod integration statuses.
 */
public class McpToolRegistry {

    public record IntegrationStatus(String id, String displayName, List<String> requiredMods, boolean enabled, String reason, List<String> toolNames) {}

    private final Map<String, McpTool> tools = new LinkedHashMap<>();
    private final List<IntegrationStatus> integrationStatuses = new ArrayList<>();

    public synchronized void register(McpTool tool) {
        tools.put(tool.name(), tool);
    }

    public synchronized void recordIntegrationStatus(IntegrationStatus status) {
        integrationStatuses.add(status);
    }

    public synchronized McpTool get(String name) {
        return tools.get(name);
    }

    public synchronized Collection<McpTool> listAll() {
        return Collections.unmodifiableList(new ArrayList<>(tools.values()));
    }

    public synchronized int size() {
        return tools.size();
    }

    public synchronized List<IntegrationStatus> getIntegrationStatuses() {
        return Collections.unmodifiableList(new ArrayList<>(integrationStatuses));
    }

    public synchronized JsonArray toMcpToolsArray() {
        JsonArray arr = new JsonArray();
        for (McpTool tool : tools.values()) {
            arr.add(tool.toMcpDefinition());
        }
        return arr;
    }

    public synchronized JsonArray toIntegrationsJson() {
        JsonArray arr = new JsonArray();
        for (IntegrationStatus st : integrationStatuses) {
            JsonObject o = new JsonObject();
            o.addProperty("id", st.id());
            o.addProperty("name", st.displayName());
            JsonArray req = new JsonArray();
            for (String m : st.requiredMods()) req.add(m);
            o.add("required_mods", req);
            o.addProperty("enabled", st.enabled());
            o.addProperty("reason", st.reason());
            JsonArray tArr = new JsonArray();
            for (String tn : st.toolNames()) tArr.add(tn);
            o.add("tools", tArr);
            arr.add(o);
        }
        return arr;
    }
}
