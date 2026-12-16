package dev.mcmcp.core.integrations;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpToolRegistry;

import java.util.List;

/**
 * Conditional integration module for an optional third-party mod.
 * Only activated and registered when its prerequisite mod(s) are loaded at runtime.
 */
public interface ModIntegration {
    String id();
    String displayName();
    List<String> requiredModIds();

    /**
     * Returns true when at least one supported mod ID is loaded AND key API classes are accessible.
     */
    boolean isAvailable(GameBridge bridge);

    /**
     * Register integration-specific MCP tools. Returns the names of tools registered.
     */
    List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config);
}
